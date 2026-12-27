"""The autocomplete service: the five examples put together.

Two paths, as in production systems:

* **Write path (offline).** Searches are appended to a query log
  (:meth:`AutocompleteService.record`). Periodically :meth:`rebuild` runs the
  aggregation (example 2), picks shard boundaries from the new scores
  (example 5) and builds a fresh set of tries with their top-k caches
  (example 1). Only then is the new *snapshot* swapped in, in one assignment,
  so readers see either the old tries or the new ones, never a half-built one.
* **Read path (online).** :meth:`suggest` normalises the prefix, asks the
  router which shards to query, and merges their ranked answers (examples 3
  and 4). It never touches the log or the aggregator, so a burst of searches
  cannot slow suggestions down.

Suggestions therefore lag the log by one rebuild (minutes to an hour in real
systems). That is the usual trade: a trending query appears after the next
build, while every keystroke is a handful of dictionary lookups.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import threading
from dataclasses import dataclass

from autocomplete.aggregation import DAY_MS, FrequencyAggregator
from autocomplete.clock import Clock, SystemClock
from autocomplete.metrics import Registry
from autocomplete.sharding import PrefixRangeRouter, balanced_boundaries
from autocomplete.text import normalize_prefix


@dataclass(frozen=True)
class Snapshot:
    """One immutable build: its version, when it was built and the router that serves it."""

    version: int
    built_at: int
    router: PrefixRangeRouter
    queries: int


class AutocompleteService:
    """Query log in, ranked suggestions out. Thread-safe."""

    def __init__(
        self,
        clock: Clock | None = None,
        shards: int = 4,
        boundaries: list[str] | None = None,
        cache_k: int = 10,
        period_ms: int = DAY_MS,
        decay: tuple[int, int] = (1, 2),
        window_periods: int = 7,
        min_count: int = 5,
        fuzzy_penalty: int = 4,
    ) -> None:
        """``boundaries`` fixes the shard ranges; without it each rebuild balances ``shards`` by score."""
        if shards < 1:
            raise ValueError("at least one shard")
        self.clock = clock or SystemClock()
        self.shard_count = len(boundaries) if boundaries else shards
        self.fixed_boundaries = boundaries
        self.cache_k = cache_k
        self.fuzzy_penalty = fuzzy_penalty
        self.aggregator = FrequencyAggregator(period_ms, decay, window_periods, min_count)
        self._log_lock = threading.Lock()
        self._rebuild_lock = threading.Lock()  # one build at a time, so versions never repeat
        self._snapshot = Snapshot(0, self.clock.now_ms(), PrefixRangeRouter([""], cache_k, fuzzy_penalty), 0)
        self._init_metrics()

    def _init_metrics(self) -> None:
        """The counters ``GET /metrics`` shows (see :mod:`autocomplete.metrics`)."""
        reg = self.registry = Registry()
        self.m_requests = reg.counter("http_requests_total", "HTTP requests by route and status",
                                      ("method", "route", "status"))
        self.m_latency = reg.histogram("http_request_duration_seconds", "HTTP request latency in seconds, all routes")
        self.m_suggest_latency = reg.histogram("suggest_origin_duration_seconds",
                                               "GET /suggest latency in seconds, edge cache hits left out")
        self.m_suggest = reg.counter("suggest_requests_total", "Suggest calls by edge cache outcome", ("cache",))
        self.m_shard = reg.counter("shard_requests_total", "Requests the router sent to each shard", ("shard",))
        self.m_rebuilds = reg.counter("index_rebuilds_total", "Snapshots built and swapped in")
        self.m_logged = reg.counter("queries_logged_total", "Searches appended to the query log")
        reg.gauge("index_version", "Snapshot version being served", fn=lambda: self._snapshot.version)
        reg.gauge("index_queries", "Queries in the serving snapshot", fn=lambda: self._snapshot.queries)
        reg.gauge("index_age_seconds", "Time since the serving snapshot was built",
                  fn=lambda: (self.clock.now_ms() - self._snapshot.built_at) / 1000)

    # -- write path --------------------------------------------------------------------
    def record(self, raw_query: str) -> str | None:
        """Log one search at the clock's time; return the normalised query (None if empty)."""
        with self._log_lock:
            logged = self.aggregator.record(self.clock.now_ms(), raw_query)
        if logged is not None:
            self.m_logged.inc()
        return logged

    def ingest(self, entries: list[tuple[int, str]]) -> None:
        """Bulk-load ``(timestamp_ms, raw query)`` log lines (a replay or a batch import)."""
        with self._log_lock:
            self.aggregator.ingest(entries)
        self.m_logged.inc(len(entries))

    def rebuild(self) -> dict:
        """Aggregate, build new tries and swap them in; return a summary of the new snapshot."""
        with self._rebuild_lock:
            now = self.clock.now_ms()
            with self._log_lock:
                self.aggregator.expire(now)
                scores = self.aggregator.scores(now)
            if self.fixed_boundaries:
                boundaries = self.fixed_boundaries
            elif len(scores) >= self.shard_count:
                boundaries = balanced_boundaries(scores, self.shard_count)
            else:
                boundaries = [""]
            router = PrefixRangeRouter(boundaries, self.cache_k, self.fuzzy_penalty)
            router.load(scores)  # built completely before anyone can see it
            snapshot = Snapshot(self._snapshot.version + 1, now, router, len(scores))
            self._snapshot = snapshot  # one reference assignment: atomic for readers
            self.m_rebuilds.inc()
            return self.describe(snapshot)

    # -- read path ---------------------------------------------------------------------
    def suggest(self, prefix: str, k: int = 5, fuzzy: bool = True) -> dict:
        """Ranked suggestions for ``prefix`` from the current snapshot."""
        if not 1 <= k <= self.cache_k:
            raise ValueError(f"k must be between 1 and {self.cache_k}")
        snapshot = self._snapshot  # read once: one request uses one snapshot throughout
        results, shards = snapshot.router.suggest(prefix, k, fuzzy)
        self.m_suggest.inc(cache="bypass")
        for i in shards:
            self.m_shard.inc(shard=snapshot.router.shards[i].name)
        return {
            "prefix": normalize_prefix(prefix),
            "suggestions": [s.as_dict() for s in results],
            "shards": [snapshot.router.shards[i].name for i in shards],
            "version": snapshot.version,
        }

    def describe(self, snapshot: Snapshot | None = None) -> dict:
        """Version, size and shard layout of a snapshot (default: the current one)."""
        snapshot = snapshot or self._snapshot
        return {"version": snapshot.version, "built_at": snapshot.built_at, "queries": snapshot.queries,
                "boundaries": snapshot.router.boundaries, "shards": snapshot.router.describe()}

    def stats(self) -> dict:
        """Log counters plus the current snapshot."""
        with self._log_lock:
            logged = {"ingested": self.aggregator.ingested, "dropped": self.aggregator.dropped}
        return {"log": logged, **self.describe()}
