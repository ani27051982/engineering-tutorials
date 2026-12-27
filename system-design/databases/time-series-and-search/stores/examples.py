"""The six worked examples of the README, as functions that return plain data.

Each returns JSON-ready data; ``tests/regression/scenarios.py`` pins them in
``tests/regression/golden/`` and ``python -m stores.demo`` (part of
``make run-all``) prints them.

1. :func:`compression`: Gorilla bytes per sample for five kinds of series,
   scrape jitter with and without timestamp alignment, and chunk length.
2. :func:`cardinality`: what one high-cardinality label does to series,
   memory and query cost; the inverted index; the per-metric series limit.
3. :func:`ooo_and_rollups`: out-of-order and duplicate writes; 1m and 1h
   rollups against raw data (rate across a counter reset, max, a percentile),
   storage per tier, and which tier answers which query.
4. :func:`tsdb_sharding`: sharding by series hash, by metric and by time:
   write balance, memory balance, query fan-out, and what adding a shard moves.
5. :func:`search_segments`: near-real-time refresh, segments and merges for
   1 s and 30 s refresh, tombstones skewing scores until a merge, translog
   durability and a crash.
6. :func:`distributed_search`: per-shard IDF skew and the DFS fix,
   scatter-gather top k, stale replicas and read-your-writes, failed and slow
   shards, routing skew and the routing partition, splitting 4 shards into 8.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import random

from stores.clock import FakeClock
from stores.gorilla import RAW_SAMPLE_BYTES, encoding_breakdown
from stores.hashing import stable_hash
from stores.rollup import DAY_MS, HOUR_MS, MINUTE_MS, ROW_BYTES, Rollups, choose_tier
from stores.searchcluster import SearchCluster
from stores.segments import ShardIndex
from stores.tsdb import TSDB, QueryCost, make_labels
from stores.analysis import analyze
from stores.segments import TermStats
from stores.tsquery import Engine, QueryError, _selectors, max_resolution, parse
from stores.tsshard import STRATEGIES, ShardedTSDB, imbalance, moved_fraction

T0 = 1_700_000_000_000 - (1_700_000_000_000 % (2 * HOUR_MS))  # a block boundary


def _r(x: float, n: int = 3) -> float:
    return round(x, n)


# ---------------------------------------------------------------------------
# 1. compression
# ---------------------------------------------------------------------------
def _series_kinds(n: int = 720, interval: int = 10_000) -> dict[str, list[tuple[int, float]]]:
    """Five kinds of series over one 2 h block at a 10 s scrape (720 samples), perfectly regular timestamps."""
    rng = random.Random(5)
    ts = [T0 + i * interval for i in range(n)]
    counter, cpu, out = 0.0, 40.0, {}
    out["constant gauge (up = 1)"] = [(t, 1.0) for t in ts]
    counter_vals = []
    for _ in ts:
        counter += rng.choice((0, 1, 1, 2, 3, 5, 8))
        counter_vals.append(counter)
    out["slow counter (requests_total)"] = list(zip(ts, counter_vals))
    big = []
    total = 12_345_678.0
    for _ in ts:
        total += rng.randint(9_000, 11_000)
        big.append(total)
    out["busy counter (bytes_total)"] = list(zip(ts, big))
    cpus = []
    for _ in ts:
        cpu = min(100.0, max(0.0, cpu + rng.uniform(-3, 3)))
        cpus.append(round(cpu, 2))
    out["gauge with 2 decimals (cpu %)"] = list(zip(ts, cpus))
    out["random float (latency seconds)"] = [(t, rng.expovariate(1 / 0.12)) for t in ts]
    return out


def compression() -> dict:
    """Bytes per sample for five kinds of series; jitter; chunk length."""
    kinds = _series_kinds()
    rows = []
    for name, samples in kinds.items():
        b = encoding_breakdown(samples)
        rows.append({"series": name, **b})
    counter = kinds["slow counter (requests_total)"]
    rng = random.Random(9)
    jittered = [(t + rng.randint(-2, 2), v) for t, v in counter]
    tolerance = 2
    aligned, prev, delta = [], None, None
    for t, v in jittered:  # Prometheus' scrape timestamp tolerance: snap to the expected time if within 2 ms
        if prev is not None and delta is not None and abs(t - (prev + delta)) <= tolerance:
            t = prev + delta
        if prev is not None:
            delta = t - prev
        aligned.append((t, v))
        prev = t
    jitter = [
        {"timestamps": "perfectly regular", **encoding_breakdown(counter)},
        {"timestamps": "jitter +-2 ms", **encoding_breakdown(jittered)},
        {"timestamps": "jitter +-2 ms, aligned (2 ms tolerance)", **encoding_breakdown(aligned)},
    ]
    chunk_len = []
    for per in (10, 30, 120, 720):
        b = encoding_breakdown(counter, per_chunk=per)
        chunk_len.append({"samples_per_chunk": per, "bytes_per_sample": b["bytes_per_sample"], "ratio": b["ratio"]})
    total_bytes = sum(r["bytes"] for r in rows)
    total_samples = sum(r["samples"] for r in rows)
    return {
        "raw_bytes_per_sample": RAW_SAMPLE_BYTES,
        "samples_per_series": len(counter),
        "kinds": rows,
        "mix": {"bytes_per_sample": _r(total_bytes / total_samples), "ratio": _r(RAW_SAMPLE_BYTES * total_samples /
                                                                                  total_bytes, 2)},
        "jitter": jitter,
        "chunk_length": chunk_len,
    }


# ---------------------------------------------------------------------------
# 2. cardinality
# ---------------------------------------------------------------------------
SERVICES = ["checkout", "search", "cart", "auth", "catalog"]
METHODS = ["GET", "POST", "PUT", "DELETE"]
STATUSES = ["200", "201", "404", "500", "503"]


def _base_labels(i: int) -> dict:
    return {"__name__": "http_requests_total", "service": SERVICES[i % 5], "instance": f"pod-{(i // 5) % 10}",
            "method": METHODS[(i // 50) % 4], "status": STATUSES[(i // 200) % 5]}


def _cardinality_case(name: str, extra, scrapes: int = 10, limit: int | None = None) -> dict:
    db = TSDB(max_series_per_metric=limit)
    rng = random.Random(4)
    sent = 0
    status: dict[str, int] = {}
    for k in range(scrapes):
        t = T0 + k * 10_000
        for labels in extra(k, rng):
            sent += 1
            r = db.append(make_labels(labels), t, float(k))
            status[r] = status.get(r, 0) + 1
    mem = db.memory_bytes()
    e = Engine(db.select)
    t_end = T0 + (scrapes - 1) * 10_000
    _, c1 = e.instant('sum(rate(http_requests_total{service="checkout",status=~"5.."}[1m]))', t_end)
    _, c2 = e.instant("sum by (service) (rate(http_requests_total[1m]))", t_end)
    samples = db.head_samples()
    return {
        "case": name, "series": db.active_series, "samples_sent": sent, "samples": samples,
        "rejected_series_limit": status.get("series_limit", 0),
        "postings_lists": len(db.index.by_pair), "symbols": len(db.symbols),
        "memory_bytes": mem, "bytes_per_series": round(mem["total"] / max(1, db.active_series)),
        "chunk_bytes_per_sample": _r(db.head_chunk_bytes() / max(1, samples)),
        "query_checkout_5xx": {"series": c1.series, "postings": c1.postings, "samples": c1.samples},
        "query_sum_by_service": {"series": c2.series, "postings": c2.postings, "samples": c2.samples},
    }


def cardinality() -> dict:
    """1,000 series, then a 20-value route label, then a user id label (a new series per active user)."""
    def base(k, rng):
        return [_base_labels(i) for i in range(1_000)]

    def routes(k, rng):
        return [{**_base_labels(i), "route": f"/api/v1/r{r}"} for i in range(1_000) for r in range(20)]

    def users(k, rng):
        out = [_base_labels(i) for i in range(1_000)]
        # 2,000 requests per scrape from a pool of 50,000 users: most user ids are new series
        for _ in range(2_000):
            i = rng.randrange(1_000)
            out.append({**_base_labels(i), "user_id": f"u{rng.randrange(50_000):06d}"})
        return out

    cases = [
        _cardinality_case("base: service x instance x method x status", base),
        _cardinality_case("+ route label (20 templated paths)", routes),
        _cardinality_case("+ user_id label (2,000 requests a scrape)", users),
        _cardinality_case("+ user_id label, limit 5,000 series per metric", users, limit=5_000),
    ]
    return {"scrapes": 10, "interval_s": 10, "cases": cases}


# ---------------------------------------------------------------------------
# 3. out of order, duplicates, rollups, tiers
# ---------------------------------------------------------------------------
def _ooo_case(window_ms: int) -> dict:
    db = TSDB(ooo_window_ms=window_ms)
    L = make_labels({"__name__": "temperature_celsius", "sensor": "s1"})
    agent = make_labels({"__name__": "temperature_celsius", "sensor": "s2-offline-buffer"})
    for i in range(121):  # 20 minutes of in-order samples, every 10 s
        db.append(L, T0 + i * 10_000, 20.0 + (i % 7) / 10)
    now = T0 + 120 * 10_000
    results = {}

    def batch(name, samples, labels=L):
        out: dict[str, int] = {}
        for t, v in samples:
            r = db.append(labels, t, v)
            out[r] = out.get(r, 0) + 1
        results[name] = dict(sorted(out.items()))

    batch("new series from an agent back online, first samples 2 min old (12)",
          [(now - 120_000 + i * 10_000 + 5_000, 21.0) for i in range(12)], agent)
    batch("the same batch retried (12)", [(now - 120_000 + i * 10_000 + 5_000, 21.0) for i in range(12)], agent)
    batch("2 samples between existing ones, 30 s old", [(now - 30_000 + 5_000, 20.5), (now - 20_000 + 5_000, 20.6)])
    batch("existing timestamp, another value", [(now - 50_000, 99.0)])
    batch("6 samples 15 min old", [(now - 15 * 60_000 + i * 10_000 + 3_000, 19.0) for i in range(6)])
    batch("new series, first sample 90 min old", [(now - 90 * 60_000, 18.0)],
          make_labels({"__name__": "temperature_celsius", "sensor": "s3-very-late"}))
    return {"ooo_window_min": window_ms // 60_000, "results": results, "appended": db.stats.appended,
            "out_of_order": db.stats.out_of_order}


def _rollup_store(days: int = 3):
    """A counter (with a restart on day 2) and a latency gauge, scraped every 60 s for ``days`` days."""
    rollups = Rollups((MINUTE_MS, HOUR_MS))
    db = TSDB(ooo_window_ms=10 * MINUTE_MS, rollups=rollups)
    C = make_labels({"__name__": "orders_total", "shop": "eu"})
    G = make_labels({"__name__": "checkout_latency_seconds", "shop": "eu"})
    rng = random.Random(21)
    count = 0.0
    n = days * 1_440
    reset_at = 1_440 + 600
    for i in range(n):
        t = T0 + i * 60_000
        hour = (i // 60) % 24
        count += rng.randint(20, 40) * (2 if 9 <= hour <= 20 else 1)
        if i == reset_at:
            count = 7.0  # the process restarted
        db.append(C, t, count)
        db.append(G, t, round(rng.lognormvariate(-2.0, 0.6), 4))
        if i % 60 == 0:
            db.compact()
    return db, rollups, T0 + (n - 1) * 60_000


def ooo_and_rollups() -> dict:
    """Late and repeated writes; rollups against raw data; storage per tier; tier choice."""
    ooo = [_ooo_case(0), _ooo_case(10 * MINUTE_MS)]
    db, rollups, last = _rollup_store()
    # Evaluate 1 ms before an hour boundary so raw windows and rollup windows cover the same samples.
    end = (last // HOUR_MS) * HOUR_MS - 4 * HOUR_MS - 1  # well inside what has been rolled up
    queries = []
    raw = Engine(db.select)
    tiers = {"raw": raw}
    for res, name in ((MINUTE_MS, "1m"), (HOUR_MS, "1h")):
        tiers[name] = Engine(lambda m, s, e, res=res: (rollups.select(res, m, s, e), QueryCost()), tier=res)
    for label, q, at in (
        ("orders per second over 6 h, across the restart", "rate(orders_total[6h])", T0 + 1_440 * 60_000 + 840 * 60_000 - 1),
        ("orders per second over 1 h, at the end", "rate(orders_total[1h])", end),
        ("increase over 24 h", "increase(orders_total[24h])", end),
        ("max latency over 1 h", "max_over_time(checkout_latency_seconds[1h])", end),
        ("avg latency over 1 h", "avg_over_time(checkout_latency_seconds[1h])", end),
        ("p99 latency over 1 h", "quantile_over_time(0.99, checkout_latency_seconds[1h])", end),
    ):
        row = {"query": label, "promql": q}
        for name, eng in tiers.items():
            try:
                rows, _ = eng.instant(q, at)
                row[name] = _r(rows[0][1], 4) if rows else None
            except QueryError:
                row[name] = "refused"
        queries.append(row)
    raw_bytes = sum(b.size_bytes for b in db.blocks)
    raw_samples = sum(b.samples for b in db.blocks)
    covered_days = raw_samples / 2 / 1_440
    storage = [
        {"tier": "raw (Gorilla chunks)", "rows_per_day_per_series": 1_440,
         "bytes_per_day_per_series": round(raw_bytes / 2 / covered_days)},
        {"tier": "1m rollup", "rows_per_day_per_series": 1_440, "bytes_per_day_per_series": 1_440 * ROW_BYTES},
        {"tier": "1h rollup", "rows_per_day_per_series": 24, "bytes_per_day_per_series": 24 * ROW_BYTES},
    ]
    now = T0 + 400 * DAY_MS
    choices = []
    for age_label, age, step, q in (
            ("last hour, 15 s step", HOUR_MS, 15_000, "max_over_time(m[1h])"),
            ("last 2 days, 5 min step", 2 * DAY_MS, 300_000, "max_over_time(m[1h])"),
            ("last 7 days, 1 h step", 7 * DAY_MS, HOUR_MS, "max_over_time(m[1h])"),
            ("last 7 days, 1 h step, rate over 5 min", 7 * DAY_MS, HOUR_MS, "rate(m[5m])"),
            ("last 7 days, 1 h step, p99 over 1 h", 7 * DAY_MS, HOUR_MS, "quantile_over_time(0.99, m[1h])"),
            ("30 days ago, 15 s step", 30 * DAY_MS, 15_000, "max_over_time(m[1h])"),
            ("200 days ago, 5 min step", 200 * DAY_MS, 300_000, "max_over_time(m[1h])"),
            ("3 years ago, 1 day step", 1_095 * DAY_MS, DAY_MS, "max_over_time(m[1h])")):
        choices.append({"query": age_label, "promql": q,
                        "tier": choose_tier(now, now - age, step, max_resolution=max_resolution(q))})
    return {
        "ooo": ooo,
        "rollup_input": {"days": 3, "interval_s": 60, "blocks": len(db.blocks),
                         "rows_1m": rollups.row_count(MINUTE_MS), "rows_1h": rollups.row_count(HOUR_MS)},
        "queries": queries,
        "storage": storage,
        "tier_choice": choices,
    }


# ---------------------------------------------------------------------------
# 4. sharding a TSDB
# ---------------------------------------------------------------------------
def tsdb_sharding() -> dict:
    """2,600 series of 4 metrics (one of them exploding) on 4 shards, three ways; then a 5th shard."""
    series = []
    for i in range(1_000):
        series.append({**_base_labels(i)})
    for i in range(400):
        series.append({"__name__": "node_cpu_seconds_total", "instance": f"node-{i // 8}", "cpu": str(i % 8)})
    for i in range(200):
        series.append({"__name__": "process_resident_memory_bytes", "instance": f"pod-{i}"})
    for i in range(1_000):  # the exploding metric: one series per user
        series.append({"__name__": "api_user_requests_total", "user_id": f"u{100_000 + (i * 7_919) % 900_000:06d}"})
    labels = [make_labels(s) for s in series]
    rows = []
    for strategy in STRATEGIES:
        sh = ShardedTSDB(4, strategy, time_span_ms=2 * HOUR_MS, block_ms=2 * HOUR_MS)
        for k in range(36):  # 6 hours at a 10 minute interval (enough to cross 3 time windows)
            t = T0 + k * 600_000
            for lb in labels:
                sh.append(lb, t, float(k))
        last = T0 + 35 * 600_000
        fan = {}
        for qname, matchers_q, start in (
                ("one metric, last 1 h", 'rate(http_requests_total[5m])', last - HOUR_MS),
                ("one metric, last 6 h", 'rate(http_requests_total[5m])', T0),
                ("every metric of one pod", '{instance="pod-3"}', last - HOUR_MS)):
            sel = _selectors(parse(matchers_q))[0]
            fan[qname] = len(sh.shards_for_query(list(sel.matchers), start, last))
        last_window = [0] * 4
        for lb in labels:
            last_window[sh.shard_for(lb, last)] += 1
        rows.append({
            "strategy": strategy,
            "appends_per_shard": sh.appends,
            "appends_max_over_mean": _r(imbalance(sh.appends), 2),
            "writes_now_max_over_mean": _r(imbalance(last_window), 2),
            "series_per_shard": sh.series_per_shard(),
            "query_fanout": fan,
        })
    keys = [str(lb) for lb in labels]
    moves = [{"from": 4, "to": 5, "jump_hash": _r(moved_fraction(keys, 4, 5, "jump")),
              "hash_mod_n": _r(moved_fraction(keys, 4, 5, "mod"))},
             {"from": 16, "to": 17, "jump_hash": _r(moved_fraction(keys, 16, 17, "jump")),
              "hash_mod_n": _r(moved_fraction(keys, 16, 17, "mod"))}]
    return {"series": len(labels), "shards": 4, "strategies": rows, "add_shard": moves}


# ---------------------------------------------------------------------------
# 5. one search shard: refresh, segments, merges, tombstones, translog
# ---------------------------------------------------------------------------
WORDS = ("index segment merge refresh shard replica query score term posting stem token cluster node latency "
         "series sample chunk block label metric counter gauge rollup retention kafka stream postgres btree "
         "cache disk memory network region tenant search engine lucene vector ranking").split()


def make_corpus(n: int, seed: int = 3, length: tuple[int, int] = (8, 24)) -> list[dict]:
    """``n`` synthetic documents; word popularity is Zipf-like over :data:`WORDS`."""
    rng = random.Random(seed)
    weights = [1 / (r + 1) ** 0.9 for r in range(len(WORDS))]
    docs = []
    for i in range(n):
        words = rng.choices(WORDS, weights, k=rng.randint(*length))
        docs.append({"id": f"doc-{i:05d}", "title": " ".join(words[:3]), "body": " ".join(words[3:])})
    return docs


def _nrt() -> dict:
    clock = FakeClock(0)
    shard = ShardIndex("s0", clock, refresh_interval_ms=1_000)
    clock.set(300)
    shard.index("d1", {"title": "gorilla compression", "body": "delta of delta timestamps"})
    timeline = []
    for at in (300, 600, 999, 1_000, 1_500):
        clock.set(at)
        shard.tick()
        timeline.append({"t_ms": at, "search_hits": shard.search(["gorilla"]).total,
                         "realtime_get": shard.get("d1") is not None})
    return {"refresh_interval_ms": 1_000, "indexed_at_ms": 300, "timeline": timeline}


def _segments_run(refresh_ms: float, docs: list[dict], rate_per_s: float = 100.0) -> dict:
    clock = FakeClock(0)
    shard = ShardIndex("s0", clock, refresh_interval_ms=refresh_ms, merge_factor=10)
    lags, pending = [], []
    max_segments = 0
    postings_probe = []
    for i, d in enumerate(docs):
        t = (i + 1) * 1_000 / rate_per_s
        before = shard.stats.refreshes
        clock.set(t)
        shard.tick()
        if shard.stats.refreshes > before:
            lags.extend(clock.now_ms() - p for p in pending)  # refresh ran at this tick
            pending = []
        shard.index(d["id"], {"title": d["title"], "body": d["body"]})
        pending.append(t)
        max_segments = max(max_segments, len(shard.segments))
        if i % 500 == 499:
            postings_probe.append(shard.search(["kafka", "stream"]).segments)
    clock.advance(refresh_ms)
    shard.tick()
    lags.extend(clock.now_ms() - p for p in pending)
    lags.sort()
    return {
        "refresh_interval_ms": refresh_ms, "docs": len(docs), "refreshes": shard.stats.refreshes,
        "segments_created": shard.stats.segments_created, "merges": shard.stats.merges,
        "merged_docs": shard.stats.merged_docs, "write_amplification": _r(1 + shard.stats.merged_docs / len(docs), 2),
        "segments_at_end": len(shard.segments), "max_segments": max_segments,
        "segments_per_search_avg": _r(sum(postings_probe) / len(postings_probe), 1),
        "freshness_lag_ms": {"mean": round(sum(lags) / len(lags)), "max": round(lags[-1])},
    }


def _tombstones() -> dict:
    clock = FakeClock(0)
    shard = ShardIndex("s0", clock, refresh_interval_ms=None, merge_factor=10)
    docs = make_corpus(1_000, seed=11)
    for d in docs:
        shard.index(d["id"], {"title": d["title"], "body": d["body"]})
    shard.refresh()
    probe = next(d for d in docs if "kafka" in d["body"].split())

    def snapshot(label):
        st = shard.term_stats(["kafka"])
        hits = shard.search(["kafka"], k=1_000)
        score = next(s for s, i, _ in hits.top if i == probe["id"])
        return {"state": label, "docs_in_stats": st.docs, "deleted": shard.deleted_docs, "df_kafka": st.df["kafka"],
                "live_matches": hits.total, "score_of_probe": _r(score, 4)}

    rows = [snapshot("1,000 documents")]
    kafka_docs = [d for d in docs if "kafka" in d["body"].split() and d["id"] != probe["id"]]
    for d in kafka_docs[: len(kafka_docs) // 2]:
        shard.delete(d["id"])
    shard.refresh()
    rows.append(snapshot(f"{len(kafka_docs) // 2} kafka documents deleted (tombstones)"))
    shard.force_merge()
    rows.append(snapshot("after a merge"))
    return {"probe": probe["id"], "rows": rows}


def _crash(durability: str) -> dict:
    clock = FakeClock(0)
    shard = ShardIndex("s0", clock, refresh_interval_ms=1_000, translog_durability=durability, sync_interval_ms=5_000)
    docs = make_corpus(1_200, seed=12)
    acked = 0
    for i, d in enumerate(docs):
        clock.set(i * 10.0)  # 100 docs a second for 12 s
        shard.tick()
        if i == 600:
            shard.flush()  # a commit at t = 6 s
        shard.index(d["id"], {"title": d["title"], "body": d["body"]})
        acked += 1
    rec = shard.crash_and_recover()
    survived = sum(1 for d in docs if shard.get(d["id"]) is not None)
    return {"durability": durability, "acknowledged": acked, "replayed": rec["replayed"], "lost": rec["lost"],
            "documents_after_recovery": survived}


def search_segments() -> dict:
    """Near-real-time search inside one shard copy."""
    docs = make_corpus(6_000, seed=4)
    return {
        "nrt": _nrt(),
        "segments": [_segments_run(1_000, docs), _segments_run(30_000, docs)],
        "tombstones": _tombstones(),
        "crash": [_crash("request"), _crash("async")],
    }


# ---------------------------------------------------------------------------
# 6. distributed search
# ---------------------------------------------------------------------------
def _idf_skew() -> dict:
    """Tenant routing puts every 'kafka' heavy document on one shard; local IDF then favours rare shards."""
    clock = FakeClock(0)
    rng = random.Random(17)
    docs = []
    for i in range(400):  # tenant "streams-inc": kafka everywhere
        docs.append(("streams-inc", f"si-{i:04d}", {"title": "kafka cluster", "body": "kafka topic partition "
                                                     + " ".join(rng.choices(WORDS, k=10))}))
    for t in range(12):
        for i in range(100):
            words = rng.choices(WORDS[:12], k=12)
            if i % 25 == 0:
                words += ["kafka"]
            docs.append((f"tenant-{t:02d}", f"t{t:02d}-{i:04d}", {"title": " ".join(words[:3]),
                                                                  "body": " ".join(words[3:])}))
    single = SearchCluster(clock, shards=1, replicas=0, refresh_interval_ms=None)
    multi = SearchCluster(clock, shards=4, replicas=0, refresh_interval_ms=None)
    for tenant, doc_id, src in docs:
        single.index(doc_id, src, routing=tenant)
        multi.index(doc_id, src, routing=tenant)
    single.refresh()
    multi.refresh()
    q = "kafka partition"
    ref = [h["_id"] for h in single.search(q, k=10).hits]
    out = {"query": q, "docs": len(docs), "kafka_docs_per_shard": [], "reference_top10": ref, "modes": []}
    for s in range(4):
        st = multi.copies[s][0].term_stats(["kafka"])
        out["kafka_docs_per_shard"].append({"shard": s, "docs": st.docs, "df_kafka": st.df.get("kafka", 0)})
    for mode in ("query_then_fetch", "dfs_query_then_fetch"):
        res = multi.search(q, k=10, mode=mode)
        ids = [h["_id"] for h in res.hits]
        out["modes"].append({"mode": mode, "top10": ids, "same_as_single_shard": ids == ref,
                             "overlap_with_reference": len(set(ids) & set(ref)),
                             "top3": [{"id": h["_id"], "score": round(h["_score"], 3), "shard": h["shard"]}
                                      for h in res.hits[:3]],
                             "shard_requests": res.fanout, "took_ms": _r(res.took_ms)})
    return out


def _topk_merge() -> dict:
    clock = FakeClock(0)
    cl = SearchCluster(clock, shards=8, replicas=0, refresh_interval_ms=None)
    for d in make_corpus(4_000, seed=6):
        cl.index(d["id"], {"title": d["title"], "body": d["body"]})
    cl.refresh()
    ref = [h["_id"] for h in cl.search("lucene vector ranking", k=10, mode="dfs_query_then_fetch").hits]
    terms = analyze("lucene vector ranking")
    stats = TermStats()
    for row in cl.copies:
        stats.add(row[0].term_stats(terms))
    rows = []
    for per_shard in (2, 5, 10):
        gathered = []
        for row in cl.copies:
            gathered += row[0].search(terms, per_shard, stats).top
        gathered.sort(key=lambda x: (-x[0], x[1]))
        ids = [i for _, i, _ in gathered[:10]]
        rows.append({"per_shard_k": per_shard, "candidates": len(gathered), "correct_top10": ids == ref,
                     "missing_from_top10": len(set(ref) - set(ids))})
    return {"shards": 8, "k": 10, "rows": rows}


def _replicas() -> dict:
    clock = FakeClock(0)
    cl = SearchCluster(clock, shards=1, replicas=1, refresh_interval_ms=1_000, seed=3)
    cl.index("seed", {"title": "warm", "body": "nothing"})
    clock.set(1_000)
    cl.tick()
    clock.set(1_100)
    cl.index("order-1", {"title": "invoice", "body": "paid invoice 42"})
    clock.set(1_500)  # the replica refreshes at 1,500, the primary only at 2,000
    cl.tick()
    rows = []
    for pref in (None, "user-1", "user-2"):
        seen = [cl.search("invoice", preference=pref).total for _ in range(20)]
        flips = sum(a != b for a, b in zip(seen, seen[1:]))
        rows.append({"preference": pref or "round robin", "searches": 20, "found": sum(seen),
                     "result_changed_between_searches": flips})
    clock.set(2_200)
    w = cl.index("order-2", {"title": "invoice", "body": "second invoice"}, refresh="wait_for")
    after = sum(cl.search("invoice second").total > 0 for _ in range(10))
    return {"refresh_ms": 1_000, "replica_offset_ms": 500, "window": "t = 1,500 to 2,000 ms", "searches": rows,
            "wait_for": {"written_at_ms": 2_200, "searchable_at_ms": w["searchable_at_ms"],
                         "returned_at_ms": clock.now_ms(), "found_in_10_searches": after}}


def _failures() -> dict:
    rows = []
    docs = make_corpus(2_000, seed=8)
    for label, setup in (
        ("healthy", lambda cl: None),
        ("primary of shard 0 down", lambda cl: cl.set_down(0, 0)),
        ("both copies of shard 0 down", lambda cl: (cl.set_down(0, 0), cl.set_down(0, 1))),
        ("one copy of shard 1 slow (+150 ms)", lambda cl: cl.set_slow(1, 0, 150.0)),
    ):
        clock = FakeClock(0)
        cl = SearchCluster(clock, shards=4, replicas=1, refresh_interval_ms=None, seed=5, shard_timeout_ms=100.0)
        for d in docs:
            cl.index(d["id"], {"title": d["title"], "body": d["body"]})
        cl.refresh()
        setup(cl)
        took, totals, failed, retries = [], [], 0, 0
        for _ in range(20):
            r = cl.search("cluster node latency")
            took.append(r.took_ms)
            totals.append(r.total)
            failed += r.shards_failed
            retries += r.retries
        took.sort()
        rows.append({"case": label, "searches": 20, "hits_total": max(totals), "shards_failed": failed,
                     "retries": retries, "took_ms_p50": _r(took[9], 2), "took_ms_max": _r(took[-1], 2)})
    return {"rows": rows, "shard_timeout_ms": 100.0}


def _routing() -> dict:
    rng = random.Random(13)
    tenants = [f"tenant-{i:02d}" for i in range(50)]
    weights = [1 / (r + 1) ** 1.1 for r in range(50)]
    docs = [(rng.choices(tenants, weights)[0], f"d{i:05d}") for i in range(10_000)]
    rows = []
    for label, part, use_tenant in (("by document id", 1, False), ("by tenant", 1, True),
                                    ("by tenant, routing_partition_size 3", 3, True)):
        clock = FakeClock(0)
        cl = SearchCluster(clock, shards=8, replicas=0, refresh_interval_ms=None, routing_partition_size=part)
        per = [0] * 8
        touched = set()
        for tenant, doc_id in docs:
            s = cl.route(doc_id, tenant if use_tenant else None)
            per[s] += 1
            if tenant == tenants[0]:
                touched.add(s)
        rows.append({"routing": label, "docs_per_shard": per, "max_over_mean": _r(imbalance_list(per), 2),
                     "shards_holding_top_tenant": len(touched),
                     "shards_a_tenant_search_asks": len(cl.shards_for(tenants[0] if use_tenant else None))})
    return {"docs": len(docs), "tenants": 50, "top_tenant_share": _r(sum(1 for t, _ in docs if t == tenants[0]) /
                                                                     len(docs)), "rows": rows}


def imbalance_list(xs: list[int]) -> float:
    mean = sum(xs) / len(xs)
    return max(xs) / mean if mean else 0.0


def _split() -> dict:
    clock = FakeClock(0)
    cl = SearchCluster(clock, shards=4, replicas=0, refresh_interval_ms=None)
    for d in make_corpus(3_000, seed=14):
        cl.index(d["id"], {"title": d["title"], "body": d["body"]})
    cl.refresh()
    before = cl.search("kafka stream", k=20, mode="dfs_query_then_fetch")
    new = cl.split()
    after = new.search("kafka stream", k=20, mode="dfs_query_then_fetch")
    sources = {}
    for s in range(8):
        olds = {cl.route(doc_id) for doc_id, v in new.copies[s][0].live.items() if v[1] is not None}
        sources[s] = sorted(olds)
    keys = [f"doc-{i:05d}" for i in range(3_000)]
    moved_mod = sum(stable_hash(k) % 4 != stable_hash(k) % 5 for k in keys) / len(keys)
    return {"before": cl.docs_per_shard(), "after": new.docs_per_shard(),
            "old_shards_feeding_each_new_shard": [sources[s] for s in range(8)],
            "same_top20": [h["_id"] for h in before.hits] == [h["_id"] for h in after.hits],
            "same_total": before.total == after.total,
            "docs_moving_shard_if_4_became_5": _r(moved_mod)}


def distributed_search() -> dict:
    """Scatter-gather search over shards and replicas."""
    return {"idf_skew": _idf_skew(), "topk_merge": _topk_merge(), "replicas": _replicas(), "failures": _failures(),
            "routing": _routing(), "split": _split()}


EXAMPLES = {
    "compression": compression,
    "cardinality": cardinality,
    "ooo_and_rollups": ooo_and_rollups,
    "tsdb_sharding": tsdb_sharding,
    "search_segments": search_segments,
    "distributed_search": distributed_search,
}


