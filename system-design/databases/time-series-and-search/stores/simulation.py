"""``make load-test`` part 1: both stores on a virtual clock, driven one write and one query at a time.

**Metrics ingestion.** 100,000 series (20 metrics, 50 services, 100 pods per
service) scraped every 10 s into a :class:`~stores.tsshard.ShardedTSDB` of 4
shards by series hash. Each pod is scraped at its own offset inside the
interval. At ``explosion_at_ms`` a deploy adds a ``user_id`` label to
``http_requests_total``: every scrape now carries a counter for each user seen
so far (the application never forgets a label value), ``new_user_series``
more each scrape. A dashboard runs queries every second: one service's
request rate by pod, a p99 over a minute of one pod's latency, and every 10 s
the request rate of every service. The run is repeated with a per-metric
series limit. Reported per phase: samples ingested per second, samples
refused, active series, modelled head memory, bytes per sample, query latency
(modelled from the work each shard did) and queries refused by the query limit.

**Search.** A :class:`~stores.searchcluster.SearchCluster` (1 replica per
shard) is bulk loaded with ``preload_docs`` documents, then takes
``docs_per_s`` new documents a second (Poisson) and ``queries_per_s`` searches a
second (Poisson, two terms each) for ``duration_ms``, with 1, 4 or 16 shards
and a refresh interval of 1 s or 30 s. Reported: documents indexed per
second, freshness lag (from the write until every copy can return it),
query latency p50/p95/p99 (slowest shard + merge, with a 0.4% chance of a
60 ms GC pause on any shard request), shard requests and postings scanned
per query, segments and merges.

Everything random comes from seeded generators and the clock only moves to
the next event, so the numbers are the same on every machine; the regression
suite compares them with ``tests/regression/golden/load_simulation.json``.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import heapq
import random
from dataclasses import asdict, dataclass

from stores.clock import FakeClock
from stores.examples import WORDS
from stores.metrics import Histogram
from stores.searchcluster import SearchCluster
from stores.tsdb import QueryLimitError, make_labels
from stores.tsquery import Engine
from stores.tsshard import ShardedTSDB, imbalance

COUNTERS = ["http_requests_total", "http_request_bytes_total", "rpc_calls_total", "db_queries_total",
            "cache_hits_total", "cache_misses_total", "gc_runs_total", "log_lines_total", "errors_total",
            "retries_total"]
GAUGES = ["request_duration_seconds", "cpu_usage_percent", "memory_bytes", "goroutines", "open_fds",
          "queue_depth", "heap_used_bytes", "threads", "connections", "temperature_celsius"]
METRICS = COUNTERS + GAUGES


@dataclass(frozen=True)
class MetricsWorkload:
    """The modelled scrape traffic."""

    services: int = 50
    pods_per_service: int = 100
    interval_ms: int = 10_000
    duration_ms: int = 40_000
    explosion_at_ms: int = 20_000
    new_user_series: int = 20_000
    shards: int = 4
    per_metric_limit: int = 25_000
    max_query_series: int = 30_000
    seed: int = 11

    @property
    def series(self) -> int:
        return self.services * self.pods_per_service * len(METRICS)


@dataclass(frozen=True)
class TSLatencyModel:
    """Milliseconds per unit of query work on one shard (the slowest shard decides), plus a round trip."""

    rtt_ms: float = 0.5
    shard_base_ms: float = 0.2
    per_posting_ms: float = 0.0005
    per_chunk_ms: float = 0.004
    per_sample_ms: float = 0.0002
    per_output_series_ms: float = 0.001


def _pct(h: Histogram) -> dict:
    return {k: round(v, 3) for k, v in h.percentiles().items()}


def _value(metric_i: int, k: int, rng: random.Random, state: list, si: int) -> float:
    """Next value of series ``si``: counters grow, gauges wander with two decimals or repeat."""
    if metric_i < len(COUNTERS):
        state[si] += rng.randrange(0, 20)
        return float(state[si])
    if metric_i % 3 == 0:
        return float(state[si])  # a gauge that rarely changes (threads, fds)
    state[si] = round(abs(state[si] + rng.uniform(-1, 1)), 2)
    return state[si]


def _chunk_bytes(db: ShardedTSDB) -> tuple[int, int, int]:
    """(encoded bytes, samples, chunks) over every head chunk of every shard."""
    nbytes = samples = chunks = 0
    for shard in db.shards:
        for s in shard.series.values():
            for c in [*s.chunks, s.head]:
                if c.count:
                    nbytes += c.size_bytes
                    samples += c.count
                    chunks += 1
    return nbytes, samples, chunks


def run_metrics(name: str, limit: int | None, w: MetricsWorkload = MetricsWorkload(),
                lm: TSLatencyModel = TSLatencyModel()) -> list[dict]:
    """One ingestion run; returns a row for the steady phase (first run only) and one for the explosion."""
    rng = random.Random(w.seed)
    db = ShardedTSDB(w.shards, "series", max_series_per_metric=limit, max_query_series=w.max_query_series)
    targets = []  # (offset in the interval, [(labels, metric index, state index)])
    si = 0
    for s in range(w.services):
        for p in range(w.pods_per_service):
            series = []
            for mi, m in enumerate(METRICS):
                series.append((make_labels({"__name__": m, "service": f"svc-{s:02d}", "pod": f"pod-{s:02d}-{p:02d}"}),
                               mi, si))
                si += 1
            targets.append((rng.randrange(w.interval_ms), f"svc-{s:02d}", series))
    targets.sort(key=lambda x: x[0])
    state = [rng.uniform(0, 100) if i % 20 >= 10 else 0.0 for i in range(si)]
    users: list[tuple] = []  # (labels, counter value) of every user series the application has seen
    user_targets = {}  # user series are exposed by the pod that served the user

    phases = {"steady": {"t0": 0, "t1": w.explosion_at_ms}, "explosion": {"t0": w.explosion_at_ms,
                                                                          "t1": w.duration_ms}}
    for ph in phases.values():
        ph.update(accepted=0, rejected=0, queries=Histogram("q", "", window=None), refused=0, series_read=0,
                  query_count=0)
    snap = {}
    engine = Engine(db.select)
    query_rng = random.Random(w.seed + 1)

    def phase_of(t):
        return phases["steady"] if t < w.explosion_at_ms else phases["explosion"]

    def run_query(t: int, q: str) -> None:
        ph = phase_of(t)
        ph["query_count"] += 1
        try:
            rows, cost = engine.instant(q, t)
        except QueryLimitError:
            ph["refused"] += 1
            return
        shard_ms = max((lm.shard_base_ms + lm.per_posting_ms * c.postings + lm.per_chunk_ms * c.chunks
                        + lm.per_sample_ms * c.samples) for c in db.last_shard_costs)
        ph["queries"].observe(lm.rtt_ms + shard_ms + lm.per_output_series_ms * cost.series)
        ph["series_read"] += cost.series

    rounds = w.duration_ms // w.interval_ms
    for k in range(rounds):
        base_t = k * w.interval_ms
        if base_t >= w.explosion_at_ms:
            for _ in range(w.new_user_series):
                svc = query_rng.randrange(w.services)
                pod = query_rng.randrange(w.pods_per_service)
                lab = make_labels({"__name__": "http_requests_total", "service": f"svc-{svc:02d}",
                                   "pod": f"pod-{svc:02d}-{pod:02d}", "user_id": f"u{len(users):07d}"})
                users.append([lab, 0.0])
                user_targets.setdefault(f"pod-{svc:02d}-{pod:02d}", []).append(len(users) - 1)
        next_q = base_t + 500
        for offset, svc_name, series in targets:
            t = base_t + offset
            while next_q <= t:
                sec = next_q // 1000
                svc = f"svc-{query_rng.randrange(w.services):02d}"
                pod = f"{svc.replace('svc', 'pod')}-{query_rng.randrange(w.pods_per_service):02d}"
                run_query(next_q, f'sum by (pod) (rate(http_requests_total{{service="{svc}"}}[1m]))')
                run_query(next_q, f'quantile_over_time(0.99, request_duration_seconds{{pod="{pod}"}}[1m])')
                if sec % 10 == 5:
                    run_query(next_q, "sum by (service) (rate(http_requests_total[1m]))")
                next_q += 1000
            ph = phase_of(t)
            for labels, mi, idx in series:
                r = db.append(labels, t, _value(mi, k, rng, state, idx))
                if r in ("ok", "out_of_order"):
                    ph["accepted"] += 1
                else:
                    ph["rejected"] += 1
            pod_name = series[0][0][1][1]
            for ui in user_targets.get(pod_name, ()):
                users[ui][1] += rng.randrange(1, 4)
                r = db.append(users[ui][0], t, users[ui][1])
                if r in ("ok", "out_of_order"):
                    ph["accepted"] += 1
                else:
                    ph["rejected"] += 1
        if base_t + w.interval_ms == w.explosion_at_ms:
            snap["steady"] = _snapshot(db)
    snap["explosion"] = _snapshot(db)

    rows = []
    for key, label in (("steady", "steady, before the explosion"), ("explosion", name)):
        if key == "steady" and limit is not None:
            continue
        ph = phases[key]
        secs = (ph["t1"] - ph["t0"]) / 1000
        s = snap[key]
        rows.append({
            "phase": label,
            "ingest_points_per_s": round(ph["accepted"] / secs),
            "refused_points_per_s": round(ph["rejected"] / secs),
            **s,
            "queries": ph["query_count"],
            "queries_refused": ph["refused"],
            "query_ms": _pct(ph["queries"]),
            "series_read_per_query": round(ph["series_read"] / max(1, ph["query_count"] - ph["refused"])),
        })
    return rows


def _snapshot(db: ShardedTSDB) -> dict:
    nbytes, samples, chunks = _chunk_bytes(db)
    mem = sum(s.memory_bytes()["total"] for s in db.shards)
    series = db.active_series
    return {
        "active_series": series,
        "head_memory_mb": round(mem / 1e6, 1),
        "bytes_per_series": round(mem / series),
        "bytes_per_point": round(nbytes / samples, 2),
        "marginal_bytes_per_point": round((nbytes - 16 * chunks) / max(1, samples - chunks), 2),
        "series_per_shard_max_over_mean": round(imbalance(db.series_per_shard()), 3),
    }


# ---------------------------------------------------------------------------
# search
# ---------------------------------------------------------------------------
@dataclass(frozen=True)
class SearchWorkload:
    """The modelled indexing and query traffic."""

    preload_docs: int = 12_000
    docs_per_s: float = 300.0
    queries_per_s: float = 20.0
    duration_ms: int = 15_000
    replicas: int = 1
    seed: int = 13


def _doc(rng: random.Random, i: int, weights) -> dict:
    words = rng.choices(WORDS, weights, k=rng.randint(8, 24))
    return {"title": " ".join(words[:3]), "body": " ".join(words[3:]), "id": f"doc-{i:06d}"}


def run_search(name: str, shards: int, refresh_ms: int, w: SearchWorkload = SearchWorkload()) -> dict:
    """One search configuration; returns its row of the table."""
    clock = FakeClock(0)
    rng = random.Random(w.seed)
    weights = [1 / (r + 1) ** 0.9 for r in range(len(WORDS))]
    cl = SearchCluster(clock, shards, w.replicas, refresh_interval_ms=None, seed=w.seed)
    for i in range(w.preload_docs):
        d = _doc(rng, i, weights)
        cl.index(d["id"], d)
    cl.refresh()
    for row in cl.copies:  # bulk load done: switch periodic refresh on
        for j, copy in enumerate(row):
            copy.refresh_interval_ms = refresh_ms
            copy.refresh_offset_ms = refresh_ms * j / (w.replicas + 1)
            copy.next_refresh = copy._next_after(0)
    cl.refresh_interval_ms = refresh_ms
    for c in (cl.stats,):
        c.searches = c.shard_requests = 0
    before_merges = sum(c.stats.merges for row in cl.copies for c in row)
    before_merged = sum(c.stats.merged_docs for row in cl.copies for c in row)
    before_refreshes = sum(c.stats.refreshes for row in cl.copies for c in row)  # the bulk load's own refresh

    events: list[tuple[float, int, str]] = []
    t = 0.0
    while True:
        t += rng.expovariate(w.docs_per_s / 1000)
        if t >= w.duration_ms:
            break
        events.append((t, 0, "doc"))
    t = 0.0
    while True:
        t += rng.expovariate(w.queries_per_s / 1000)
        if t >= w.duration_ms:
            break
        events.append((t, 1, "query"))
    heapq.heapify(events)
    lat = Histogram("search", "", window=None)
    lags: list[float] = []
    fanout = postings = queries = slow = 0
    doc_no = w.preload_docs
    mid = WORDS[4:]
    while events:
        t, _, kind = heapq.heappop(events)
        clock.set(t)
        cl.tick()
        if kind == "doc":
            d = _doc(rng, doc_no, weights)
            doc_no += 1
            out = cl.index(d["id"], d)
            lags.append(out["searchable_at_ms"] - t)
        else:
            q = " ".join(rng.sample(mid, 2))
            r = cl.search(q, k=10)
            lat.observe(r.took_ms)
            slow += r.took_ms >= 50
            fanout += r.fanout
            postings += r.postings
            queries += 1
    clock.set(w.duration_ms)
    cl.tick()
    # Counted at the end of the run, before the last jump below makes the tail of the documents searchable.
    refreshes = sum(c.stats.refreshes for row in cl.copies for c in row) - before_refreshes
    clock.advance(refresh_ms)
    cl.tick()
    lags.sort()
    merges = sum(c.stats.merges for row in cl.copies for c in row) - before_merges
    merged = sum(c.stats.merged_docs for row in cl.copies for c in row) - before_merged
    streamed = doc_no - w.preload_docs
    secs = w.duration_ms / 1000
    return {
        "name": name, "shards": shards, "refresh_ms": refresh_ms,
        "docs_indexed_per_s": round(streamed / secs),
        "docs_per_shard": round(sum(cl.docs_per_shard()) / shards),
        "freshness_lag_ms": {"mean": round(sum(lags) / len(lags)), "p99": round(lags[int(0.99 * (len(lags) - 1))]),
                             "max": round(lags[-1])},
        "queries": queries,
        "query_ms": _pct(lat),
        "shard_requests_per_query": round(fanout / queries, 2),
        "postings_per_query": round(postings / queries),
        "refreshes_per_s": round(refreshes / secs, 2),
        "segments_per_shard": round(sum(len(c.segments) for row in cl.copies for c in row) /
                                    (shards * (w.replicas + 1)), 1),
        "merges": merges,
        "merged_docs_per_indexed_doc": round(merged / (streamed * (w.replicas + 1)), 2),
        "queries_over_50ms": slow,
    }


SEARCH_CONFIGS = (("1 shard, refresh 1 s", 1, 1_000), ("4 shards, refresh 1 s", 4, 1_000),
                  ("16 shards, refresh 1 s", 16, 1_000), ("4 shards, refresh 30 s", 4, 30_000))


def run_all(mw: MetricsWorkload = MetricsWorkload(), sw: SearchWorkload = SearchWorkload()) -> dict:
    """Every configuration of both tables, plus the workloads that produced them."""
    metrics = run_metrics("explosion, no series limit", None, mw)
    metrics += run_metrics(f"explosion, limit {mw.per_metric_limit:,} series per metric", mw.per_metric_limit, mw)
    search = [run_search(name, n, refresh, sw) for name, n, refresh in SEARCH_CONFIGS]
    return {"metrics_workload": {**asdict(mw), "series": mw.series, "metrics": len(METRICS)},
            "metrics": metrics, "search_workload": asdict(sw), "search": search}
