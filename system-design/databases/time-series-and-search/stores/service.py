"""The two stores behind one service: what ``make run`` serves, with metrics.

:class:`StoresService` owns

* a :class:`~stores.tsshard.ShardedTSDB` (4 shards by series hash, 2 h blocks,
  10 min out-of-order window, a per-metric series limit, query limits) with
  shared :class:`~stores.rollup.Rollups` and retention per tier, and
* a :class:`~stores.searchcluster.SearchCluster` (4 shards, 1 replica,
  refresh every second, request-durable translog),

plus the metrics registry that ``GET /metrics`` exposes. Time only moves
through the injected clock; :meth:`StoresService.tick` runs the due
refreshes, block cuts and retention, and every public method calls it first,
so the service needs no background thread and behaves the same under a
:class:`~stores.clock.FakeClock` in tests.

One lock serialises the stores (each is single-writer, like one Lucene
IndexWriter or one TSDB head appender); the HTTP server is multi-threaded
around it.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import math
import threading
import time
from dataclasses import dataclass

from stores.metrics import Registry
from stores.rollup import DAY_MS, HOUR_MS, MINUTE_MS, Rollups, choose_tier
from stores.searchcluster import PartialResultsError, SearchCluster
from stores.tsdb import BLOCK_MS, REJECT_REASONS, QueryCost, QueryLimitError, make_labels
from stores.tsquery import Engine, QueryError, max_resolution
from stores.tsshard import ShardedTSDB


@dataclass(frozen=True)
class Config:
    """Everything that ``make run`` and the tests may change."""

    ts_shards: int = 4
    ts_strategy: str = "series"
    block_ms: int = BLOCK_MS
    ooo_window_ms: int = 10 * MINUTE_MS
    max_future_ms: int = 10 * MINUTE_MS
    max_series_per_metric: int | None = 100_000
    max_query_series: int = 50_000
    max_query_samples: int = 20_000_000
    raw_retention_ms: int = 15 * DAY_MS
    m1_retention_ms: int = 90 * DAY_MS
    h1_retention_ms: int = 730 * DAY_MS
    search_shards: int = 4
    replicas: int = 1
    refresh_interval_ms: float | None = 1_000
    routing_partition_size: int = 1
    shard_timeout_ms: float = 100.0
    translog_durability: str = "request"
    seed: int = 7


class StoresService:
    """Time-series writes and queries, document indexing and search, metrics."""

    def __init__(self, clock, config: Config = Config()) -> None:
        self.clock = clock
        self.config = config
        self.lock = threading.RLock()
        self.rollups = Rollups((MINUTE_MS, HOUR_MS))
        self.tsdb = ShardedTSDB(config.ts_shards, config.ts_strategy, block_ms=config.block_ms,
                                ooo_window_ms=config.ooo_window_ms,
                                max_series_per_metric=config.max_series_per_metric,
                                max_query_series=config.max_query_series,
                                max_query_samples=config.max_query_samples, rollups=self.rollups)
        self.search_cluster = SearchCluster(clock, config.search_shards, config.replicas, config.refresh_interval_ms,
                                            config.routing_partition_size, shard_timeout_ms=config.shard_timeout_ms,
                                            seed=config.seed, translog_durability=config.translog_durability)
        self.tiers = (("raw", 0, config.raw_retention_ms), ("1m", MINUTE_MS, config.m1_retention_ms),
                      ("1h", HOUR_MS, config.h1_retention_ms))
        self.retention_dropped = {"raw_blocks": 0, "1m_rows": 0, "1h_rows": 0}
        self._next_retention = 0
        self._build_metrics()

    # --------------------------------------------------------------- metrics
    def _ts_stat(self, name: str, reason: str | None = None) -> float:
        total = 0
        for s in self.tsdb.shards:
            v = getattr(s.stats, name)
            total += v[reason] if reason else v
        return float(total)

    def _build_metrics(self) -> None:
        r = self.registry = Registry()
        self.m_requests = r.counter("http_requests_total", "HTTP requests by method, route and status",
                                    ("method", "route", "status"))
        self.m_http_latency = r.histogram("http_request_duration_seconds", "Server time per HTTP request")
        self.m_ts_query_latency = r.histogram("tsdb_query_duration_seconds", "Server time per time-series query")
        self.m_search_latency = r.histogram("search_query_duration_seconds", "Server time per search")
        self.m_search_model = r.histogram("search_query_model_latency_seconds",
                                          "Modelled scatter-gather latency per search (slowest shard + merge)")
        r.counter("tsdb_samples_appended_total", "Samples accepted (in order and out of order)",
                  fn=lambda: self._ts_stat("appended"))
        r.counter("tsdb_samples_out_of_order_total", "Samples accepted inside the out-of-order window",
                  fn=lambda: self._ts_stat("out_of_order"))
        r.counter("tsdb_samples_duplicate_total", "Repeated samples (same time, same value) ignored",
                  fn=lambda: self._ts_stat("duplicates"))
        self.m_rejected = r.counter("tsdb_samples_rejected_total", "Samples refused, by reason", ("reason",))
        r.counter("tsdb_series_created_total", "Series created in the head", fn=lambda: self._ts_stat("series_created"))
        r.counter("tsdb_series_removed_total", "Series garbage collected from the head after a block cut",
                  fn=lambda: self._ts_stat("series_removed"))
        r.counter("tsdb_blocks_cut_total", "2 h blocks cut from the head", fn=lambda: self._ts_stat("blocks_cut"))
        r.gauge("tsdb_active_series", "Series in the head", fn=lambda: self.tsdb.active_series)
        r.gauge("tsdb_head_memory_bytes", "Modelled head memory (series, labels, symbols, postings, chunks)",
                fn=lambda: sum(s.memory_bytes()["total"] for s in self.tsdb.shards))
        r.gauge("tsdb_head_bytes_per_sample", "Encoded chunk bytes per sample in the head",
                fn=self._bytes_per_sample)
        r.gauge("tsdb_blocks", "Blocks kept (raw retention)", fn=lambda: sum(len(s.blocks) for s in self.tsdb.shards))
        r.gauge("tsdb_rollup_rows", "Rollup rows kept (1m and 1h)",
                fn=lambda: sum(self.rollups.row_count(res) for res in self.rollups.resolutions))
        self.m_ts_queries = r.counter("tsdb_queries_total", "Time-series queries by result", ("result",))
        self.m_ts_query_series = r.counter("tsdb_query_series_total", "Series read by queries")
        self.m_ts_query_samples = r.counter("tsdb_query_samples_total", "Samples read by queries")
        self.m_docs = r.counter("search_docs_total", "Document writes by result", ("result",))
        self.m_searches = r.counter("search_queries_total", "Searches by mode", ("mode",))
        cl = self.search_cluster
        r.counter("search_shard_requests_total", "Shard requests sent by searches", fn=lambda: cl.stats.shard_requests)
        r.counter("search_shard_failures_total", "Shard requests that failed (copy down)",
                  fn=lambda: cl.stats.shard_failures)
        r.counter("search_shard_timeouts_total", "Shard requests that timed out", fn=lambda: cl.stats.shard_timeouts)
        r.counter("search_shard_retries_total", "Shard requests retried on another copy", fn=lambda: cl.stats.retries)
        r.counter("search_partial_results_total", "Searches answered without every shard",
                  fn=lambda: cl.stats.partial)
        r.counter("search_refreshes_total", "Refreshes (all copies)",
                  fn=lambda: sum(c.stats.refreshes for row in cl.copies for c in row))
        r.counter("search_merges_total", "Segment merges (all copies)",
                  fn=lambda: sum(c.stats.merges for row in cl.copies for c in row))
        r.gauge("search_segments", "Searchable segments (all copies)",
                fn=lambda: sum(len(c.segments) for row in cl.copies for c in row))
        r.gauge("search_docs_not_yet_searchable", "Writes in primary buffers waiting for a refresh",
                fn=lambda: sum(len(row[0].buffer) for row in cl.copies))
        r.gauge("search_deleted_docs", "Tombstoned documents still in primary segments",
                fn=lambda: sum(row[0].deleted_docs for row in cl.copies))
        r.gauge("search_replicas_out_of_sync", "Replica copies out of the in-sync set",
                fn=lambda: sum(cl.replicas + 1 - len(s) for s in cl.in_sync))
        for reason in REJECT_REASONS:
            self.m_rejected.inc(0, reason=reason)

    def _bytes_per_sample(self) -> float:
        samples = sum(s.head_samples() for s in self.tsdb.shards)
        nbytes = sum(s.head_chunk_bytes() for s in self.tsdb.shards)
        return round(nbytes / samples, 3) if samples else 0.0

    def metrics_text(self) -> str:
        """What ``GET /metrics`` answers. Under the lock: the gauges walk the stores while writers change them."""
        with self.lock:
            return self.registry.expose()

    # ------------------------------------------------------------------ time
    def tick(self) -> None:
        """Due refreshes, block cuts and retention. Called by every public method."""
        with self.lock:
            now = int(self.clock.now_ms())
            self.search_cluster.tick()
            self.tsdb.compact(now)
            if now < self._next_retention:
                return
            self._next_retention = now + MINUTE_MS  # retention runs at most once a minute
            c = self.config
            for s in self.tsdb.shards:
                self.retention_dropped["raw_blocks"] += s.drop_blocks_before(now - c.raw_retention_ms)
            self.retention_dropped["1m_rows"] += self.rollups.drop_before(MINUTE_MS, now - c.m1_retention_ms)
            self.retention_dropped["1h_rows"] += self.rollups.drop_before(HOUR_MS, now - c.h1_retention_ms)

    # ------------------------------------------------------------ time series
    def write(self, series: list[dict]) -> dict:
        """Append ``[{"labels": {...}, "samples": [[t_ms, value], ...]}, ...]``.

        A sample more than ``max_future_ms`` ahead of the clock is refused: it would move the shard's newest
        time, close the windows that are still being written, and make every correct sample "too late".
        """
        out = {"accepted": 0, "out_of_order": 0, "duplicates": 0, "rejected": {r: 0 for r in REJECT_REASONS}}
        parsed = []
        for item in series:
            labels = make_labels(item["labels"])
            samples = []
            for pair in item["samples"]:
                t, v = pair
                if isinstance(t, bool) or not isinstance(t, int) or isinstance(v, bool) or \
                        not isinstance(v, (int, float)):
                    raise ValueError("a sample is [integer milliseconds, number]")
                if not -(1 << 63) <= t < 1 << 63:
                    raise ValueError("a timestamp must fit in 64 bits")
                samples.append((t, float(v)))
            parsed.append((labels, samples))
        with self.lock:
            self.tick()
            now = int(self.clock.now_ms())
            newest = now + self.config.max_future_ms
            for labels, samples in parsed:
                for t, v in samples:
                    status = self.tsdb.append(labels, t, v) if t <= newest else "too_far_in_future"
                    if status == "ok":
                        out["accepted"] += 1
                    elif status == "out_of_order":
                        out["accepted"] += 1
                        out["out_of_order"] += 1
                    elif status == "duplicate":
                        out["duplicates"] += 1
                    else:
                        out["rejected"][status] += 1
                        self.m_rejected.inc(reason=status)
            self.tsdb.compact(now)
        return out

    def query(self, q: str, time_ms: int | None = None, start: int | None = None, end: int | None = None,
              step: int | None = None) -> dict:
        """An instant query (``time_ms``) or a range query (``start``, ``end``, ``step``).

        Both read raw samples while they are kept, except a range query whose step and window are coarse
        enough for a rollup tier; what is older than the raw retention comes from the rollups.
        """
        started = time.perf_counter()
        warnings: list[str] = []
        try:
            with self.lock:
                self.tick()
                now = int(self.clock.now_ms())
                at = now if time_ms is None else time_ms
                first, last = (at, at) if start is None else (start, end)
                coarsest = max_resolution(q)
                tier = choose_tier(now, first, 0 if start is None else step, self.tiers, coarsest)
                if tier is None:
                    raise QueryError("no tier holds data that old (beyond every retention)")
                rolled_up_to = self.rolled_up_until()
                if tier != "raw" and last >= rolled_up_to:
                    # Rollups are written when a block is cut, so the newest hours exist only as raw
                    # samples. Answer from raw while raw still holds the start; otherwise say what is missing.
                    if now - first <= self.config.raw_retention_ms:
                        tier = "raw"
                    else:
                        warnings.append(f"samples after {rolled_up_to} are not rolled up yet; "
                                        f"the {tier} tier answers up to that time only")
                if tier == "raw":
                    engine = Engine(self.tsdb.select)
                else:
                    res = MINUTE_MS if tier == "1m" else HOUR_MS
                    if res > coarsest > 0:
                        warnings.append(f"only {tier} rows are kept for that time, too few for the window of this "
                                        "query: points are missing (use a longer range)")
                    engine = Engine(lambda m, s, e, res=res: self._select_rollup(res, m, s, e), tier=res)
                if start is None:
                    rows, cost = engine.instant(q, at)
                    data = {"resultType": "vector",
                            "result": [{"metric": dict(lbl), "value": [at, _num(v)]} for lbl, v in rows]}
                else:
                    rows, cost = engine.range(q, start, end, step)
                    data = {"resultType": "matrix",
                            "result": [{"metric": dict(lbl), "values": [[t, _num(v)] for t, v in pts]}
                                       for lbl, pts in rows]}
                self.m_ts_query_series.inc(cost.series)
                self.m_ts_query_samples.inc(cost.samples)
        except QueryLimitError:
            self.m_ts_queries.inc(result="limit")
            raise
        except QueryError:
            self.m_ts_queries.inc(result="error")
            raise
        self.m_ts_queries.inc(result="ok")
        self.m_ts_query_latency.observe(time.perf_counter() - started)
        out = {"status": "success", "tier": tier, "data": data,
               "stats": {"series": cost.series, "samples": cost.samples, "chunks": cost.chunks,
                         "postings": cost.postings}}
        if warnings:
            out["warnings"] = warnings
        return out

    def _select_rollup(self, resolution: int, matchers, start: int, end: int):
        """Rollup rows under the same limits as raw samples (a row counts as one sample), with their cost."""
        out = self.rollups.select(resolution, matchers, start, end, self.config.max_query_series,
                                  self.config.max_query_samples)
        return out, QueryCost(series=len(out), samples=sum(len(rows) for _, rows in out))

    def rolled_up_until(self) -> int:
        """Rollups cover every sample before this time (the end of the newest block cut on every shard)."""
        # A shard's head starts where its last cut block ended; shards that never saw a sample do not count.
        ends = [s.head_min_block for s in self.tsdb.shards if s.head_min_block is not None]
        return min(ends) if ends else 0

    # ---------------------------------------------------------------- search
    def index_doc(self, doc: dict, refresh: str | None = None) -> dict:
        doc_id = doc.get("id")
        if not isinstance(doc_id, str) or not doc_id or len(doc_id) > 128:
            raise ValueError("id must be a string of 1 to 128 characters")
        source = {k: "" if doc.get(k) is None else doc[k] for k in ("title", "body")}
        if not all(isinstance(v, str) for v in source.values()):
            raise ValueError("title and body must be strings")
        version, if_version = doc.get("version"), doc.get("if_version")
        for name, v, least in (("version", version, 1), ("if_version", if_version, 0)):
            if v is not None and (isinstance(v, bool) or not isinstance(v, int) or v < least):
                raise ValueError(f"{name} must be an integer >= {least}")
        if version is not None and if_version is not None:
            raise ValueError("give version (external) or if_version (optimistic), not both")
        routing = _routing(doc.get("routing"))
        with self.lock:
            self.tick()
            out = self.search_cluster.index(doc_id, source, routing, version,
                                            "external" if version is not None else "internal",
                                            None if refresh == "wait_for" else refresh, if_version)
        if refresh == "wait_for" and out["result"] in ("created", "updated", "noop"):
            self._wait_until(out["searchable_at_ms"])
        self.m_docs.inc(result=out["result"])
        return out

    def _wait_until(self, t_ms: float) -> None:
        """``refresh=wait_for``: wait (without the lock) for the next refresh, then run it."""
        if t_ms != float("inf"):
            self.clock.sleep(t_ms - self.clock.now_ms())
        self.tick()

    def delete_doc(self, doc_id: str, routing: str | None = None, refresh: str | None = None) -> dict:
        with self.lock:
            self.tick()
            out = self.search_cluster.delete(doc_id, _routing(routing), None if refresh == "wait_for" else refresh)
        if refresh == "wait_for" and out["result"] == "deleted":
            self._wait_until(out["searchable_at_ms"])
        self.m_docs.inc(result=out["result"])
        return out

    def get_doc(self, doc_id: str, routing: str | None = None) -> dict | None:
        with self.lock:
            self.tick()
            return self.search_cluster.get(doc_id, _routing(routing))

    def search(self, q: str, k: int = 10, mode: str = "query_then_fetch", preference: str | None = None,
               operator: str = "or", allow_partial: bool = True, routing: str | None = None) -> dict:
        started = time.perf_counter()
        with self.lock:
            self.tick()
            try:
                res = self.search_cluster.search(q, k, mode, preference, operator, allow_partial, _routing(routing))
            except PartialResultsError:
                self.m_searches.inc(mode=mode)
                raise
        self.m_searches.inc(mode=mode)
        self.m_search_model.observe(res.took_ms / 1000)
        self.m_search_latency.observe(time.perf_counter() - started)
        return res.view()

    def refresh(self) -> dict:
        with self.lock:
            self.search_cluster.refresh()
            return {"refreshed": True, "segments": sum(self.search_cluster.segments_per_shard())}

    def status(self) -> dict:
        """A small summary for ``/health`` and the demo."""
        with self.lock:
            return {"status": "ok", "active_series": self.tsdb.active_series,
                    "docs": sum(self.search_cluster.docs_per_shard())}


def _routing(value) -> str | None:
    """A routing key: absent, or a string of 1 to 128 characters."""
    if value is not None and not (isinstance(value, str) and 1 <= len(value) <= 128):
        raise ValueError("routing must be a string of 1 to 128 characters")
    return value


def _num(v: float) -> str:
    """Prometheus encodes sample values as strings ("NaN", "+Inf" included), with every digit of the float."""
    if math.isnan(v):
        return "NaN"
    if math.isinf(v):
        return "+Inf" if v > 0 else "-Inf"
    return repr(float(v))
