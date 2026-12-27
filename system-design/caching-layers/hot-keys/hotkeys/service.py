"""The hot-key-aware cache tier: detection, near cache, key splitting, replicas, coalescing, counters.

:class:`HotKeyService` is what ``make run`` serves and what the simulation
drives, request by request. A read goes through these steps:

1. **Rate limit** per ``(client, key)`` when a client id is given.
2. **Report** the read to the detector of the key's owner shard (sampled).
   The report is sent for every *logical* read, also for reads the near
   cache answers; otherwise the mitigation hides the heat it reacts to and
   the key flaps (``detect_on="shard"`` shows that bug).
3. **Near cache**: a key on the published hot list is answered from the
   application server's own memory for ``near_ttl_ms``.
4. **Key copies**: a split key is read from a random copy ``key#i`` of its
   ``N`` copies, each on a different shard.
5. **Coalescing**: while a fetch for the same cache key is in flight from this
   application server, the read waits for it instead of sending another.
6. **Shard or replica**: the owner shard (or one of the read replicas added
   to a shard that owns a hot key) admits the operation or sheds it (503).
7. **Origin** on a miss, and the copy is filled for the next reader.

Every ``detect_every_ms`` the detectors are evaluated and the hot list is
published: new hot keys are near-cached, split to the number of copies their
rate needs, and their shard gets read replicas when configured.

A write (``put_item``) writes the origin first, then updates every copy of
the key, version-guarded (a copy never goes back to an older version), and
deletes the entries a later merge or split would find again: the unsplit
entry while the key is split, and copies left over from a larger split. A copy
whose shard sheds the update keeps the old value until a retry lands (the
update is retried with jittered exponential backoff, ``repair_retries``
times, always writing the origin's current version), its short TTL
(``copy_ttl_ms``) or the next write: that is the divergence of split copies.
An unsplit key has the long ``cache_ttl_ms`` instead, so there a dropped
update can stay visible for minutes (``repairs_dropped`` counts it).
Near caches are not invalidated: their staleness is bounded by their TTL.

``like`` increments a **sharded counter**: ``counter_shards`` sub-counters
``key#likes<i>`` on different shards, each updated with an atomic increment;
``likes`` reads the aggregate, recomputed at most every
``aggregate_every_ms`` (so a hot counter costs one write per like and one
fan-out read per interval, at the price of a count that lags by up to that
interval). The sub-counters are the only copy of the count, so they never
expire and are never evicted. When a node sheds its part of the aggregation
the last aggregate is shown, with its age, until the next interval.

All times come from the injected clock. The shards' capacity is the model of
:class:`~hotkeys.cache.ShardLoad`, so a wall-clock server overloads exactly
like the virtual-clock simulation.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import heapq
import random
import threading
from dataclasses import dataclass, field

from hotkeys.cache import CacheShard, KeyRateLimiter, NearCache, Origin, SingleFlight
from hotkeys.clock import Clock
from hotkeys.detection import HotKeyDetector
from hotkeys.metrics import Registry
from hotkeys.partitioning import AdaptiveSplitter, HashRing, copy_name, copy_owner, forget_oldest

#: Latency buckets in seconds: 50 us to 1 s (model latencies are small).
LATENCY_BUCKETS = (0.00005, 0.0001, 0.00025, 0.0005, 0.001, 0.002, 0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 1.0)


@dataclass
class Config:
    """Every knob of the cache tier; ``make run`` serves the defaults plus a rate limit per (client, key)."""

    shards: int = 16
    capacity_per_s: float = 1_000.0      # operations per second per cache node
    max_queue_ms: float = 50.0           # shed an operation that would wait longer
    max_entries: int = 10_000            # entries per cache node, least recently used evicted
    max_counters: int = 100_000          # sub-counters per cache node; beyond it a new counter is refused
    vnodes: int = 64
    app_nodes: int = 1                   # application servers, each with its own near cache
    near_cache: bool = True
    near_ttl_ms: float = 500.0
    near_max_entries: int = 1_000
    splitting: bool = True
    split_target: float = 0.3            # each copy adds at most this share of a node's capacity
    max_copies: int = 16
    split_hold_ms: float = 2_000.0
    split_hysteresis: bool = True
    copy_spread: str = "successors"      # or "hash"
    copy_ttl_ms: float = 5_000.0
    copy_versioning: bool = True         # set-if-newer on copies
    hot_replicas: int = 0                # read replicas added to a shard that owns a hot key
    replica_lag_ms: float = 20.0
    coalescing: bool = True
    cache_ttl_ms: float = 600_000.0
    detect_threshold: float = 0.2        # hot above 20% of one node's capacity
    sample_rate: float = 0.1
    window_ms: float = 1_000.0
    buckets: int = 5
    detect_every_ms: float = 100.0
    detect_on: str = "logical"           # "shard": count only reads that reach a shard (the bug)
    sketch_width: int = 1024
    sketch_depth: int = 4
    top_k: int = 32
    rate_limit_per_s: float | None = None  # per (client, key)
    rate_limit_burst: float = 20.0
    repair_retries: int = 5              # retries of a cache update an overloaded node shed (0 = none)
    repair_base_ms: float = 20.0         # first retry after up to this long (full jitter, doubling)
    counter_shards: int = 16             # 1 = one plain counter
    aggregate_every_ms: float = 200.0
    network_ms: float = 0.5              # one way, application server to cache node
    origin_ms: float = 5.0
    near_hit_ms: float = 0.02
    seed: int = 1


@dataclass
class ReadResult:
    """What one read returned and how it got there."""

    status: str                 # ok, overloaded, rate_limited, version_unknown
    key: str
    value: str | None = None
    version: int = 0
    source: str = ""            # near_cache, shard, copy, replica, origin
    node: str = ""              # cache node (or replica) that served it
    copies: int = 1
    coalesced: bool = False
    latency_ms: float = 0.0
    stale_ms: float = 0.0

    def view(self) -> dict:
        """JSON-ready form for the HTTP API."""
        return {"key": self.key, "value": self.value, "version": self.version, "source": self.source,
                "node": self.node, "copies": self.copies, "coalesced": self.coalesced,
                "model_latency_ms": round(self.latency_ms, 3), "stale_ms": round(self.stale_ms, 3)}


@dataclass
class WriteResult:
    """What one write did to the origin and the cached copies."""

    key: str
    version: int
    copies: int
    copies_updated: int
    copies_failed: list[str] = field(default_factory=list)
    latency_ms: float = 0.0

    def view(self) -> dict:
        """JSON-ready form."""
        return {"key": self.key, "version": self.version, "copies": self.copies,
                "copies_updated": self.copies_updated, "copies_failed": self.copies_failed,
                "model_latency_ms": round(self.latency_ms, 3)}


class HotKeyService:
    """The cache tier in front of an origin database, with every hot-key mitigation switchable."""

    def __init__(self, clock: Clock, config: Config | None = None, registry: Registry | None = None) -> None:
        """Build the shards, ring, detectors, near caches and metrics."""
        self.clock = clock
        self.cfg = cfg = config or Config()
        self.rng = random.Random(cfg.seed)
        self.lock = threading.RLock()
        names = [f"shard-{i:02d}" for i in range(cfg.shards)]
        self.ring = HashRing(names, cfg.vnodes)
        self.shards = {n: CacheShard(n, cfg.capacity_per_s, cfg.max_queue_ms, cfg.max_entries, cfg.max_counters)
                       for n in names}
        self.detectors = {
            n: HotKeyDetector(cfg.capacity_per_s, clock, threshold=cfg.detect_threshold, sample_rate=cfg.sample_rate,
                              window_ms=cfg.window_ms, buckets=cfg.buckets, width=cfg.sketch_width,
                              depth=cfg.sketch_depth, k=cfg.top_k, seed=cfg.seed * 1000 + i)
            for i, n in enumerate(names)}
        self.near = [NearCache(cfg.near_ttl_ms, cfg.near_max_entries) for _ in range(cfg.app_nodes)]
        self.flights = [SingleFlight() for _ in range(cfg.app_nodes)]
        self.splitter = AdaptiveSplitter(cfg.capacity_per_s, target=cfg.split_target, max_copies=cfg.max_copies,
                                         hold_ms=cfg.split_hold_ms, hysteresis=cfg.split_hysteresis,
                                         copy_ttl_ms=cfg.copy_ttl_ms)
        self.limiter = (KeyRateLimiter(cfg.rate_limit_per_s, cfg.rate_limit_burst)
                        if cfg.rate_limit_per_s else None)
        self.origin = Origin()
        self.hot: dict[str, float] = {}             # published hot list: key -> rate per second
        self.first_detected: dict[str, float] = {}  # key -> time it first became hot
        self.became_hot: dict[str, int] = {}        # key -> how many times it became hot (flapping)
        self._next_detect = 0.0
        self._newest: dict[str, int] = {}  # key -> newest version, kept when a reader asked for a higher one
        # counter key -> (computed at, aggregate or None, when to try again)
        self._agg: dict[str, tuple[float, int | None, float]] = {}
        self._repairs: list[tuple[float, int, str, str, str, int]] = []  # (due, seq, key, cname, shard, attempt)
        self._repair_seq = 0
        self.stats = {k: 0 for k in (
            "reads", "near_hits", "coalesced", "origin_reads", "stale_reads", "overloaded", "rate_limited",
            "writes", "copy_update_failures", "repairs_done", "repairs_dropped", "likes", "likes_lost",
            "aggregations", "aggregations_shed", "split_changes", "replicas_added", "detected")}
        self.reads_by_source: dict[str, int] = {}
        self.registry = registry or Registry()
        self._init_metrics()

    # ------------------------------------------------------------------ metrics
    def _init_metrics(self) -> None:
        r = self.registry
        self.m_latency = r.histogram("cache_read_model_latency_seconds",
                                     "modelled read latency (network, queue, service, origin)", LATENCY_BUCKETS)
        self.m_requests = r.counter("http_requests_total", "HTTP requests", ("method", "route", "status"))
        self.m_http_latency = r.histogram("http_request_duration_seconds", "server time per HTTP request")
        self._synced: dict[tuple, float] = {}
        self.m_reads = r.counter("cache_reads_total", "reads by where they were answered", ("source",))
        self.m_shard_ops = r.counter("cache_shard_operations_total", "operations a cache node served", ("node",))
        self.m_shard_rej = r.counter("cache_shard_rejections_total", "operations shed by an overloaded node",
                                     ("node",))
        self.m_events = r.counter("hotkey_events_total", "hot-key events", ("event",))
        r.gauge("hotkey_hot_keys", "keys on the published hot list", fn=lambda: len(self.hot))
        r.gauge("hotkey_split_keys", "keys split into more than one copy",
                fn=lambda: len(self.splitter.split_keys()))
        r.gauge("hotkey_max_copies", "copies of the most split key",
                fn=lambda: max(self.splitter.split_keys().values(), default=1))
        r.gauge("hotkey_near_cache_entries", "entries in all near caches", fn=lambda: sum(len(n) for n in self.near))
        r.gauge("hotkey_detector_memory_bytes", "sketch and top-k memory of all detectors",
                fn=lambda: sum(d.memory_bytes for d in self.detectors.values()))
        self.m_busiest = r.gauge("cache_shard_busy_until_ms", "queued work on the busiest node, in ms",
                                 fn=lambda: self._busiest_backlog())

    def _busiest_backlog(self) -> float:
        now = self.clock.now_ms()
        nodes = [s.load for s in self.shards.values()] + [r.load for s in self.shards.values() for r in s.replicas]
        return max(0.0, max(load.busy_until for load in nodes) - now)

    def _sync(self, counter, labels: dict, total: float) -> None:
        key = (counter.name, tuple(sorted(labels.items())))
        delta = total - self._synced.get(key, 0.0)
        if delta > 0:
            counter.inc(delta, **labels)
            self._synced[key] = total

    def refresh_metrics(self) -> None:
        """Copy the plain counters kept on the hot path into the registry (called before a scrape)."""
        with self.lock:
            self.maybe_detect()  # without reads nothing else would let a key cool, and the gauges would stay up
            for source, n in self.reads_by_source.items():
                self._sync(self.m_reads, {"source": source}, n)
            for shard in self.shards.values():
                for node in (shard, *shard.replicas):
                    self._sync(self.m_shard_ops, {"node": node.name}, node.load.ops)
                    self._sync(self.m_shard_rej, {"node": node.name}, node.load.rejected)
            for event, n in self.stats.items():
                if event != "reads":  # cache_reads_total has them, by source
                    self._sync(self.m_events, {"event": event}, n)

    # ------------------------------------------------------------------ detection
    def owner(self, key: str) -> str:
        """The shard that owns ``key`` (and runs its detector)."""
        return self.ring.owner(key)

    def maybe_detect(self) -> None:
        """Evaluate the detectors and publish the hot list, at most every ``detect_every_ms``."""
        now = self.clock.now_ms()
        if self._repairs and self._repairs[0][0] <= now:
            self._run_repairs(now)
        if now < self._next_detect:
            return
        self._next_detect = now + self.cfg.detect_every_ms
        for detector in self.detectors.values():
            newly, cooled = detector.evaluate()
            for hk in newly:
                self.hot[hk.key] = hk.rate_per_s
                self.first_detected.setdefault(hk.key, now)
                self.became_hot[hk.key] = self.became_hot.get(hk.key, 0) + 1
                forget_oldest(self.first_detected)
                forget_oldest(self.became_hot)
                self.stats["detected"] += 1
                if self.cfg.hot_replicas:
                    shard = self.shards[self.owner(hk.key)]
                    while len(shard.replicas) < self.cfg.hot_replicas:
                        shard.add_replica(self.cfg.replica_lag_ms, now)
                        self.stats["replicas_added"] += 1
            for key in cooled:
                self.hot.pop(key, None)
                for near in self.near:
                    near.invalidate(key)
            for key, hk in detector.hot.items():
                self.hot[key] = hk.rate_per_s
        if self.cfg.splitting:
            for key in sorted(set(self.hot) | set(self.splitter.split_keys())):
                rate = self.hot.get(key)
                if rate is None:
                    rate = self.detectors[self.owner(key)].estimate_rate(key)
                before = self.splitter.copies(key)
                after = self.splitter.update(key, rate, now)
                if after != before:
                    self.stats["split_changes"] += 1

    def hot_view(self, top: int = 10) -> dict:
        """The published hot list and each detector's top candidates (``GET /hot``)."""
        with self.lock:
            self.maybe_detect()
            hot = []
            for key in sorted(self.hot, key=lambda k: (-self.hot[k], k)):
                now_hot = self.detectors[self.owner(key)].hot.get(key)
                hot.append({"key": key, "rate_per_s": round(self.hot[key], 1), "shard": self.owner(key),
                            "copies": self.splitter.copies(key) if self.cfg.splitting else 1,
                            "near_cached": self.cfg.near_cache,
                            "replicas": len(self.shards[self.owner(key)].replicas),
                            "since_ms": now_hot.since_ms if now_hot else None})
            candidates = []
            for name, detector in self.detectors.items():
                for key, rate in detector.top(top):
                    candidates.append({"key": key, "rate_per_s": round(rate, 1), "shard": name})
            candidates.sort(key=lambda c: (-c["rate_per_s"], c["key"]))
            return {"threshold_per_s": self.cfg.detect_threshold * self.cfg.capacity_per_s,
                    "sample_rate": self.cfg.sample_rate, "window_ms": self.cfg.window_ms, "hot": hot,
                    "top": candidates[:top]}

    # ------------------------------------------------------------------ reads
    def _count(self, source: str) -> None:
        self.reads_by_source[source] = self.reads_by_source.get(source, 0) + 1

    def get_item(self, key: str, app: int = 0, client: str | None = None, min_version: int = 0) -> ReadResult:
        """Read ``key`` through the whole path; ``min_version`` enforces monotonic reads for a session.

        A session only knows versions it was given, so a ``min_version`` the
        origin has not reached yet is a mistake or an attack: the answer is
        ``version_unknown``. The origin is asked once and the answer is
        remembered until the next write, otherwise an invented version would
        send every read of a hot key past the near cache to the origin.
        """
        with self.lock:
            cfg, now = self.cfg, self.clock.now_ms()
            self.maybe_detect()
            self.stats["reads"] += 1
            if self.limiter is not None and client and not self.limiter.allow(client, key, now):
                self.stats["rate_limited"] += 1
                self._count("rate_limited")
                return ReadResult("rate_limited", key, latency_ms=cfg.near_hit_ms)
            if cfg.detect_on == "logical":
                self.detectors[self.owner(key)].record(key)
            if min_version > self._newest.get(key, min_version):
                self._count("version_unknown")
                return ReadResult("version_unknown", key, version=self._newest[key], latency_ms=cfg.near_hit_ms)
            hot = key in self.hot
            near = self.near[app]
            if cfg.near_cache and hot:
                entry = near.get(key, now)
                if entry is not None and entry.version >= min_version:
                    self.stats["near_hits"] += 1
                    copies = self.splitter.copies(key) if cfg.splitting else 1
                    return self._done(ReadResult("ok", key, entry.value, entry.version, "near_cache", f"app-{app}",
                                                 copies, latency_ms=cfg.near_hit_ms), now)
            copies = self.splitter.copies(key) if cfg.splitting else 1
            index = self.rng.randrange(copies) if copies > 1 else 0
            cname = copy_name(key, index, copies)
            flight_key = f"{cname}@{min_version}"
            if cfg.coalescing:
                flight = self.flights[app].join(flight_key, now)
                if flight is not None:
                    done_at, leader = flight
                    self.stats["coalesced"] += 1
                    r = ReadResult(leader.status, key, leader.value, leader.version, leader.source, leader.node,
                                   leader.copies, True, done_at - now)
                    if cfg.near_cache and hot:
                        near.put(key, r.value, r.version, now, done_at)
                    return self._done(r, now)
            shard = self.shards[copy_owner(self.ring, key, index, copies, cfg.copy_spread)]
            node = shard
            if shard.replicas:
                pick = self.rng.randrange(len(shard.replicas) + 1)
                node = shard if pick == 0 else shard.replicas[pick - 1]
            wait = node.load.admit(now)
            if wait is None:
                self.stats["overloaded"] += 1
                r = ReadResult("overloaded", key, node=node.name, copies=copies, latency_ms=2 * cfg.network_ms)
                self._count("overloaded")
                return r
            if cfg.detect_on == "shard":
                self.detectors[self.owner(key)].record(key)
            latency = 2 * cfg.network_ms + wait
            entry = node.get(cname, now)
            source = "replica" if node is not shard else ("copy" if copies > 1 else "shard")
            if entry is None or entry.version < min_version:
                value, version = self.origin.read(key)
                self.stats["origin_reads"] += 1
                latency += cfg.origin_ms
                shard.set(cname, value, version, now, cfg.copy_ttl_ms if copies > 1 else cfg.cache_ttl_ms,
                          if_newer=cfg.copy_versioning)
                source = "origin"
                if version < min_version:
                    self._newest[key] = version
                    forget_oldest(self._newest)
                    self._count("version_unknown")
                    return ReadResult("version_unknown", key, version=version, node=node.name, copies=copies,
                                      latency_ms=latency)
            else:
                value, version = entry.value, entry.version
            r = ReadResult("ok", key, value, version, source, node.name, copies, False, latency)
            if cfg.coalescing:
                self.flights[app].start(flight_key, now + latency, r)
            if cfg.near_cache and hot:
                near.put(key, value, version, now, now + latency)
            return self._done(r, now)

    def _done(self, r: ReadResult, now: float) -> ReadResult:
        # Stale = older than the version that was current when the read *started* (a write that
        # lands while the read is in flight is concurrent with it, not a staleness bug).
        r.stale_ms = self.origin.staleness_ms(r.key, r.version, now)
        if r.stale_ms > 0:
            self.stats["stale_reads"] += 1
        self._count("coalesced" if r.coalesced else r.source)
        self.m_latency.observe(r.latency_ms / 1000)
        return r

    # ------------------------------------------------------------------ writes
    def put_item(self, key: str) -> WriteResult:
        """Write a new version to the origin, then update every copy (version-guarded).

        Entries that are not in use now but may be read again are deleted: the
        unsplit entry while the key is split, and the copies of a larger split
        that have not expired yet. ``copies_failed`` names every entry whose
        update or delete was shed; those are retried.
        """
        with self.lock:
            cfg, now = self.cfg, self.clock.now_ms()
            self.maybe_detect()
            value, version = self.origin.write(key, now)
            self._newest.pop(key, None)
            self.stats["writes"] += 1
            copies = self.splitter.copies(key) if cfg.splitting else 1
            failed, latency, updated = [], cfg.origin_ms, 0
            in_use = [(copy_name(key, i, copies), copy_owner(self.ring, key, i, copies, cfg.copy_spread))
                      for i in range(copies)]
            left_over = [(key, self.owner(key))] if copies > 1 else []  # a merge would read the unsplit entry again
            high = self.splitter.recent_copies(key, now) if cfg.splitting else 1
            left_over += [(copy_name(key, i, high), copy_owner(self.ring, key, i, high, cfg.copy_spread))
                          for i in range(copies if copies > 1 else 0, high if high > copies else 0)]
            for n, (cname, owner) in enumerate(in_use + left_over):
                shard = self.shards[owner]
                wait = shard.load.admit(now)
                if wait is None:
                    failed.append(cname)
                    self._schedule_repair(now, key, cname, shard.name, 0)
                    continue
                latency = max(latency, cfg.origin_ms + 2 * cfg.network_ms + wait)
                if n >= copies:
                    shard.delete(cname, now)
                else:
                    updated += 1
                    shard.set(cname, value, version, now, cfg.copy_ttl_ms if copies > 1 else cfg.cache_ttl_ms,
                              if_newer=cfg.copy_versioning)
            self.stats["copy_update_failures"] += len(failed)
            return WriteResult(key, version, copies, updated, failed, latency)

    def _schedule_repair(self, now: float, key: str, cname: str, shard: str, attempt: int) -> None:
        if attempt >= self.cfg.repair_retries:
            self.stats["repairs_dropped"] += 1
            return
        delay = self.rng.uniform(0, self.cfg.repair_base_ms * 2 ** attempt)  # full jitter
        self._repair_seq += 1
        heapq.heappush(self._repairs, (now + delay, self._repair_seq, key, cname, shard, attempt))

    def _run_repairs(self, now: float) -> None:
        """Retry shed cache updates whose backoff has passed, writing the origin's *current* version.

        The key may have been split or merged since: an entry that is no longer
        in use is deleted, not filled again (later writes would not reach it).
        """
        while self._repairs and self._repairs[0][0] <= now:
            _, _, key, cname, name, attempt = heapq.heappop(self._repairs)
            shard = self.shards[name]
            if shard.load.admit(now) is None:
                self._schedule_repair(now, key, cname, name, attempt + 1)
                continue
            copies = self.splitter.copies(key) if self.cfg.splitting else 1
            if cname not in {copy_name(key, i, copies) for i in range(copies)}:
                shard.delete(cname, now)
            else:
                value, version = self.origin.read(key)
                self.stats["origin_reads"] += 1
                shard.set(cname, value, version, now, self.cfg.copy_ttl_ms if copies > 1 else self.cfg.cache_ttl_ms,
                          if_newer=self.cfg.copy_versioning)
            self.stats["repairs_done"] += 1

    # ------------------------------------------------------------------ counters
    def counter_name(self, key: str, index: int) -> str:
        """The cache key of sub-counter ``index`` of ``key``."""
        return f"{key}#likes" if self.cfg.counter_shards <= 1 else f"{key}#likes{index}"

    def _counter_shard(self, key: str, index: int) -> CacheShard:
        if self.cfg.counter_shards <= 1:
            return self.shards[self.owner(f"{key}#likes")]
        succ = self.ring.successors(f"{key}#likes")
        return self.shards[succ[index % len(succ)]]

    def like(self, key: str) -> tuple[str, int, float]:
        """One like: an atomic increment on a random sub-counter. Returns ``(status, sub_counter, latency_ms)``."""
        with self.lock:
            cfg, now = self.cfg, self.clock.now_ms()
            n = max(1, cfg.counter_shards)
            index = self.rng.randrange(n) if n > 1 else 0
            shard = self._counter_shard(key, index)
            wait = shard.load.admit(now)
            if wait is None:
                self.stats["likes_lost"] += 1
                return "overloaded", index, 2 * cfg.network_ms
            if shard.incr(self.counter_name(key, index), 1, now) is None:  # no room for one more counter
                self.stats["likes_lost"] += 1
                return "overloaded", index, 2 * cfg.network_ms + wait
            self.stats["likes"] += 1
            return "ok", index, 2 * cfg.network_ms + wait

    def likes_exact(self, key: str) -> int:
        """The true sum of every sub-counter (reads the stores directly; for tests and reports)."""
        now = self.clock.now_ms()
        total = 0
        for i in range(max(1, self.cfg.counter_shards)):
            entry = self._counter_shard(key, i).get(self.counter_name(key, i), now)
            total += int(entry.value) if entry else 0
        return total

    def likes(self, key: str) -> dict:
        """The aggregated count, recomputed (one read per sub-counter) at most every ``aggregate_every_ms``.

        A sum that misses a shed sub-counter would be wrong, so then the last
        aggregate stays, with its age. ``likes`` and ``age_ms`` are None when
        there is no earlier one.
        """
        with self.lock:
            now = self.clock.now_ms()
            n = max(1, self.cfg.counter_shards)
            at, value, retry_at = self._agg.pop(key, (now, None, now))
            if now >= retry_at:
                total, shed = 0, 0
                for i in range(n):
                    shard = self._counter_shard(key, i)
                    if shard.load.admit(now) is None:  # the aggregation read costs each shard one operation
                        shed += 1
                        continue
                    entry = shard.get(self.counter_name(key, i), now)
                    total += int(entry.value) if entry else 0
                retry_at = now + self.cfg.aggregate_every_ms
                if shed:
                    self.stats["aggregations_shed"] += 1
                else:
                    at, value = now, total
                    self.stats["aggregations"] += 1
            self._agg[key] = (at, value, retry_at)
            forget_oldest(self._agg)
            return {"key": key, "likes": value, "age_ms": None if value is None else now - at, "sub_counters": n}

    # ------------------------------------------------------------------ helpers
    def warm(self, keys) -> None:
        """Load ``keys`` into their owner shards at version 1 without using capacity (a warm cache)."""
        with self.lock:
            now = self.clock.now_ms()
            for key in keys:
                value, version = self.origin.read(key)
                self.shards[self.owner(key)].set(key, value, version, now, self.cfg.cache_ttl_ms)
            self.origin.reads = 0

    def shard_load(self) -> dict[str, dict]:
        """Operations served and shed per node (primaries and replicas)."""
        out = {}
        for shard in self.shards.values():
            for node in (shard, *shard.replicas):
                out[node.name] = {"ops": node.load.ops, "rejected": node.load.rejected}
        return out
