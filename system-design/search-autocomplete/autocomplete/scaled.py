"""The scaled autocomplete service: every "Going deeper" piece put together behind one object.

Compared with :class:`autocomplete.service.AutocompleteService` (the five
examples in one process), a request here goes through:

1. the **edge cache** for short prefixes (:mod:`autocomplete.edge`), unless
   the answer is personalised;
2. the **cluster router**: version-pinned scatter-gather over prefix-range
   shards with replicas and failover (:mod:`autocomplete.cluster`). Hedging is
   off here unless a ``hedge`` policy is passed: the calls are function calls
   in one process, and only the simulation's transport gives them a latency;
3. the **trending layer** merged in at query time, at most ``trending_slots``
   entries (:mod:`autocomplete.trending`);
4. the **query-time blocklist** (:mod:`autocomplete.safety`);
5. the user's **history**, at most ``history_budget`` entries
   (:mod:`autocomplete.personalize`).

Writes: :meth:`record` appends to the query log (for the next build), the
trending counters and the user's history. :meth:`rebuild` runs the offline
build (:mod:`autocomplete.snapshot`) and a blue-green deploy;
:meth:`rollback` flips back; :meth:`block` adds a term at query time and
purges cached answers that contain it.

The edge cache lives in this object to keep the lesson in one process; in
production it is the CDN in front of the service, driven by the same
``Cache-Control`` header.

A ``user`` passed to :meth:`record` or :meth:`suggest` is taken as proven: the
HTTP API checks the user's signed token before it calls either
(:mod:`autocomplete.identity`).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import threading

from autocomplete.aggregation import DAY_MS, FrequencyAggregator
from autocomplete.clock import Clock, SystemClock
from autocomplete.cluster import DeployRejected, HedgePolicy, ServingCluster, Transport, direct_transport
from autocomplete.edge import EdgeCache, cache_control
from autocomplete.metrics import Registry
from autocomplete.personalize import UserHistory, blend_history
from autocomplete.safety import DEFAULT_BLOCKED_TERMS, Blocklist
from autocomplete.snapshot import IndexBuilder, SnapshotStore
from autocomplete.text import normalize_prefix
from autocomplete.trending import TrendingLayer, blend_trending


class ScaledAutocomplete:
    """Edge cache + sharded, replicated, blue-green index + trending + safety + personalisation."""

    supports_users = True

    def __init__(
        self,
        clock: Clock | None = None,
        shards: int = 4,
        replicas_per_shard: int = 2,
        cache_k: int = 10,
        blocked_terms: tuple[str, ...] = DEFAULT_BLOCKED_TERMS,
        trending: bool = True,
        edge: bool = True,
        trending_slots: int = 2,
        history_budget: int = 2,
        min_count: int = 5,
        period_ms: int = DAY_MS,
        hedge: HedgePolicy | None = None,
        transport: Transport = direct_transport,
        trending_kwargs: dict | None = None,
    ) -> None:
        """Nothing is served until the first :meth:`rebuild`."""
        self.clock = clock or SystemClock()
        self.cache_k = cache_k
        self.trending_slots = trending_slots
        self.history_budget = history_budget
        self.aggregator = FrequencyAggregator(period_ms=period_ms, min_count=min_count)
        self.blocklist = Blocklist(blocked_terms)
        self.builder = IndexBuilder(shards, cache_k, self.blocklist)
        self.store = SnapshotStore()
        self.cluster = ServingCluster(shards, replicas_per_shard, hedge=hedge, transport=transport)
        self.trending = TrendingLayer(self.clock, k=cache_k, blocklist=self.blocklist,
                                      **(trending_kwargs or {})) if trending else None
        self.history = UserHistory(self.clock)
        self.edge = EdgeCache(self.clock) if edge else None
        self._log_lock = threading.Lock()
        self._build_lock = threading.Lock()
        self._baseline_lock = threading.Lock()
        self._init_metrics()

    # -- metrics ------------------------------------------------------------------------
    def _init_metrics(self) -> None:
        reg = self.registry = Registry()
        stats = self.cluster.stats
        self.m_requests = reg.counter("http_requests_total", "HTTP requests by route and status",
                                      ("method", "route", "status"))
        self.m_latency = reg.histogram("http_request_duration_seconds", "HTTP request latency in seconds, all routes")
        self.m_suggest_latency = reg.histogram("suggest_origin_duration_seconds",
                                               "GET /suggest latency in seconds, edge cache hits left out")
        self.m_suggest = reg.counter("suggest_requests_total", "Suggest calls by edge cache outcome", ("cache",))
        self.m_shard = reg.counter("shard_requests_total", "Requests the router sent to each shard", ("shard",))
        self.m_blocked = reg.counter("blocked_suggestions_total", "Suggestions removed by the blocklist",
                                     ("stage",))
        self.m_deploys = reg.counter("index_deploys_total", "Snapshot deploys by result", ("result",))
        self.m_rollbacks = reg.counter("index_rollbacks_total", "Rollbacks to the previous snapshot")
        self.m_logged = reg.counter("queries_logged_total", "Searches appended to the query log")
        self.m_trending_served = reg.counter("trending_suggestions_total",
                                             "Suggestions served from the trending layer")
        self.m_history_served = reg.counter("history_suggestions_total", "Suggestions served from user history")
        reg.counter("router_hedges_total", "Backup requests sent after the shard p95", fn=lambda: stats.hedges)
        reg.counter("router_hedge_wins_total", "Backup requests that answered first", fn=lambda: stats.hedge_wins)
        reg.counter("router_failovers_total", "Replicas skipped because they refused", fn=lambda: stats.failovers)
        reg.counter("router_partial_responses_total", "Answers missing at least one shard",
                    fn=lambda: stats.partial)
        reg.counter("router_version_retries_total", "Requests restarted because their pinned version was unloaded",
                    fn=lambda: stats.version_retries)
        reg.counter("router_fuzzy_fallbacks_total", "Exact lookups that found nothing and fanned out",
                    fn=lambda: stats.fuzzy_fallbacks)
        reg.gauge("index_version", "Snapshot version being served",
                  fn=lambda: self.cluster.serving.version if self.cluster.serving else 0)
        reg.gauge("index_queries", "Queries in the serving snapshot",
                  fn=lambda: self.cluster.serving.queries if self.cluster.serving else 0)
        reg.gauge("index_age_seconds", "Time since the serving snapshot's log watermark",
                  fn=lambda: (self.clock.now_ms() - self.cluster.serving.watermark) / 1000
                  if self.cluster.serving else 0)
        reg.gauge("edge_cache_entries", "Answers held by the edge cache",
                  fn=lambda: len(self.edge) if self.edge is not None else 0)
        reg.gauge("trending_queries", "Queries the trending layer boosts right now",
                  fn=lambda: len(self.trending.trending()) if self.trending else 0)
        reg.gauge("blocklist_terms", "Terms blocked at query time", fn=lambda: len(self.blocklist))

    # -- write path ---------------------------------------------------------------------
    def record(self, raw_query: str, user: str | None = None) -> str | None:
        """A search was submitted: log it, count it for trending, add it to the user's history."""
        with self._log_lock:
            logged = self.aggregator.record(self.clock.now_ms(), raw_query)
        if logged is None:
            return None
        self.m_logged.inc()
        if user:
            if self.trending is not None:
                self.trending.record(logged, user)
            self.history.record(user, logged)
        return logged

    def ingest(self, entries: list[tuple[int, str]]) -> None:
        """Bulk-load ``(timestamp_ms, raw query)`` log lines."""
        with self._log_lock:
            self.aggregator.ingest(entries)
        self.m_logged.inc(len(entries))

    def rebuild(self, boundaries: list[str] | None = None, check: bool = True) -> dict:
        """Offline build + blue-green deploy. Raises :class:`DeployRejected` (the old version keeps serving)."""
        with self._build_lock:
            now = self.clock.now_ms()
            # Only the scoring reads the log. Building the tries takes far longer, and
            # searches must not wait for it to be logged.
            with self._log_lock:
                self.aggregator.expire(now)
                scores = self.aggregator.scores(now)
            snap = self.builder.build(scores, self.store.next_version(), now, now, boundaries=boundaries)
            self.store.publish(snap, in_use=self._versions_in_use())
            self.m_blocked.inc(len(snap.removed), stage="build")
            try:
                self.cluster.deploy(snap, self.blocklist, check=check)
            except DeployRejected:
                self.m_deploys.inc(result="rejected")
                raise
            self.m_deploys.inc(result="serving")
            self._sync_baseline()
            return self.describe()

    def _versions_in_use(self) -> list[int]:
        return [s.version for s in (self.cluster.serving, self.cluster.previous) if s is not None]

    def _sync_baseline(self) -> None:
        """Trending compares with what is served *now*: a rollback may have landed right after a deploy."""
        if self.trending is None:
            return
        with self._baseline_lock:
            if self.cluster.serving is not None:
                self.trending.set_baseline(self.cluster.serving.scores)

    def deploy(self, version: int, check: bool = True) -> dict:
        """Deploy an already published build (used to show validation and rollback)."""
        snap = self.store.get(version)
        try:
            self.cluster.deploy(snap, self.blocklist, check=check)
        except DeployRejected:
            self.m_deploys.inc(result="rejected")
            raise
        self.m_deploys.inc(result="serving")
        self._sync_baseline()
        return self.describe()

    def rollback(self) -> dict:
        """Flip back to the previous snapshot (still loaded in the other slot)."""
        self.cluster.rollback()
        self.m_rollbacks.inc()
        self._sync_baseline()
        if self.edge is not None:
            self.edge.clear()  # answers from the bad version must not outlive it
        return self.describe()

    def block(self, term: str) -> dict:
        """Block ``term`` at query time now, and purge every cached answer that shows it."""
        added = self.blocklist.add(term)
        purged = 0
        if self.edge is not None:
            purged = self.edge.purge_where(
                lambda key, value: any(self.blocklist.blocks(r["query"]) for r in value["rows"]))
        return {"blocked": term, "added": added, "purged": purged, "blocklist_version": self.blocklist.version}

    # -- read path ----------------------------------------------------------------------
    def _global_rows(self, p: str, fuzzy: bool) -> dict:
        """The shared (non-personal) answer for ``p``: cluster + trending + query-time blocklist."""
        route = self.cluster.suggest(p, self.cache_k, fuzzy, float(self.clock.now_ms()))
        for shard, n in route.sent.items():
            self.m_shard.inc(n, shard=f"shard-{shard}")
        rows = [{**s.as_dict(), "source": "index"} for s in route.suggestions]
        if self.trending is not None:
            rows = blend_trending(rows, self.trending.top(p, self.cache_k), self.cache_k, self.trending_slots, p)
        rows, dropped = self.blocklist.filter(rows, key=lambda r: r["query"])
        if dropped:
            self.m_blocked.inc(dropped, stage="query")
        return {"rows": rows, "version": route.version, "shards": [f"shard-{i}" for i in route.shards],
                "partial": route.partial}

    def suggest(self, prefix: str, k: int = 5, fuzzy: bool = True, user: str | None = None) -> dict:
        """Ranked suggestions for ``prefix``; ``user`` adds their own history (and turns shared caching off).

        Pass a ``user`` only after checking who is asking: the answer shows that user's searches.
        """
        if not 1 <= k <= self.cache_k:
            raise ValueError(f"k must be between 1 and {self.cache_k}")
        p = normalize_prefix(prefix)
        history: list[tuple[str, int]] = []
        if user and self.history_budget:
            # Filter every match, then cut: a blocked search must not use up one of the slots.
            history, dropped = self.blocklist.filter(
                self.history.matches(user, p, self.history.max_per_user), key=lambda h: h[0])
            if dropped:
                self.m_blocked.inc(dropped, stage="history")
        key = (p, fuzzy)
        answer, outcome = None, "bypass"
        # A request that carries a user goes past the shared cache to the origin (a CDN
        # bypasses requests with a session cookie): its answer may be personal.
        shared = self.edge is not None and not user and self.edge.ttl_for(p) > 0
        if shared:
            answer = self.edge.get(key)
            outcome = "hit" if answer is not None else "miss"
        elif self.edge is not None and user:
            self.edge.bypass()
        storable = True
        if answer is None:
            generation = self.edge.generation if self.edge is not None else 0
            answer = self._global_rows(p, fuzzy)
            # A partial answer would outlive the outage by a whole TTL; one that was computed
            # before a purge would bring back what the purge removed.
            storable = not answer["partial"]
            if shared and storable:
                storable = self.edge.put(key, answer, self.edge.ttl_for(p), generation)
        rows = answer["rows"]
        if history:
            rows = blend_history(rows, history, k, self.history_budget, p)
        rows = [dict(r) for r in rows[:k]]
        self.m_suggest.inc(cache=outcome)
        served_trending = sum(r["source"] == "trending" for r in rows)
        served_history = sum(r["source"] == "history" for r in rows)
        if served_trending:
            self.m_trending_served.inc(served_trending)
        if served_history:
            self.m_history_served.inc(served_history)
        return {"prefix": p, "suggestions": rows, "version": answer["version"], "shards": answer["shards"],
                "partial": answer["partial"], "cache": outcome,
                "cache_control": cache_control(p, bool(user), self.edge.ttls if self.edge is not None else {},
                                               storable)}

    # -- introspection ------------------------------------------------------------------
    def describe(self) -> dict:
        """Serving snapshot, previous one, shard layout and the last deploys."""
        serving, previous = self.cluster.serving, self.cluster.previous
        return {"version": serving.version if serving else 0,
                "previous": previous.version if previous else None,
                "snapshot": serving.describe() if serving else None,
                "shards": self.cluster.describe(),
                "deploys": list(self.cluster.deploys)}

    def stats(self) -> dict:
        """Log counters, router counters, cache stats, trending queries and the serving snapshot."""
        with self._log_lock:
            logged = {"ingested": self.aggregator.ingested, "dropped": self.aggregator.dropped}
        s = self.cluster.stats
        edge = self.edge.stats if self.edge is not None else None
        return {
            "log": logged,
            "router": {"requests": s.requests, "shard_requests": s.shard_requests, "hedges": s.hedges,
                       "failovers": s.failovers, "partial": s.partial, "fuzzy_fallbacks": s.fuzzy_fallbacks},
            "edge": {"hits": edge.hits, "misses": edge.misses, "purged": edge.purged, "bypassed": edge.bypassed}
            if edge else None,
            "trending": self.trending.trending() if self.trending else [],
            "blocklist": self.blocklist.terms(),
            "published": self.store.versions(),
            **self.describe(),
        }
