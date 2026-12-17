"""The building blocks of the cache tier: shards with a capacity, replicas, near caches.

* :class:`ShardLoad` models one cache node's capacity. Every operation takes
  ``1000 / capacity_per_s`` ms of the node's time, operations queue in FIFO
  order, and an operation that would wait more than ``max_queue_ms`` is
  rejected at once (load shedding: a fast error beats a slow timeout). The
  model is the same on the virtual clock of the simulation and on the wall
  clock of ``make run``, so the HTTP service overloads exactly like the
  simulation does.
* :class:`CacheShard` is a node's key-value store with versioned entries and
  TTLs. ``set`` with ``if_newer=True`` keeps the higher version, so a late,
  reordered update cannot overwrite a newer one.
* :class:`Replica` is a read replica of a shard that applies writes
  ``lag_ms`` later: more read capacity, and a window of stale reads.
* :class:`NearCache` is the small LRU inside each application server that
  holds detected hot keys for a short TTL: no network at all, bounded staleness.
* :class:`SingleFlight` coalesces concurrent misses for the same key into
  one fetch (all callers get the leader's answer).
* :class:`Origin` is the database behind the cache: the source of truth, with
  a version per key and the time each version was written (to measure how
  stale a cached read was).
* :class:`KeyRateLimiter` is a token bucket per ``(client, key)``.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections import OrderedDict, deque
from dataclasses import dataclass


@dataclass
class Entry:
    """A cached value with the origin version it came from and when it expires."""

    value: str
    version: int
    expires_at: float


class ShardLoad:
    """A single FIFO server: fixed service time per operation, bounded queue."""

    def __init__(self, capacity_per_s: float, max_queue_ms: float = 50.0) -> None:
        """``capacity_per_s`` operations per second at 100% utilisation."""
        if capacity_per_s <= 0:
            raise ValueError("capacity must be positive")
        self.capacity_per_s = capacity_per_s
        self.service_ms = 1000.0 / capacity_per_s
        self.max_queue_ms = max_queue_ms
        self.busy_until = 0.0
        self.ops = 0
        self.rejected = 0
        self.offered = 0

    def admit(self, now_ms: float) -> float | None:
        """Queue one operation; returns its wait plus service time in ms, or None when shed."""
        self.offered += 1
        start = self.busy_until if self.busy_until > now_ms else now_ms
        if start - now_ms > self.max_queue_ms:
            self.rejected += 1
            return None
        self.busy_until = start + self.service_ms
        self.ops += 1
        return start - now_ms + self.service_ms


class CacheShard:
    """One cache node: entries with versions and TTLs, its load, and optional read replicas."""

    def __init__(self, name: str, capacity_per_s: float, max_queue_ms: float = 50.0) -> None:
        """Create an empty node."""
        self.name = name
        self.load = ShardLoad(capacity_per_s, max_queue_ms)
        self.store: dict[str, Entry] = {}
        self.replicas: list[Replica] = []

    def get(self, key: str, now_ms: float) -> Entry | None:
        """The entry, or None when absent or expired (an expired entry is dropped)."""
        entry = self.store.get(key)
        if entry is not None and entry.expires_at <= now_ms:
            del self.store[key]
            return None
        return entry

    def set(self, key: str, value: str, version: int, now_ms: float, ttl_ms: float, if_newer: bool = True) -> bool:
        """Store a value; with ``if_newer`` an older version than the one held is ignored. True if stored."""
        held = self.get(key, now_ms)
        if if_newer and held is not None and held.version > version:
            return False
        self.store[key] = Entry(value, version, now_ms + ttl_ms)
        for replica in self.replicas:
            replica.ship(key, Entry(value, version, now_ms + ttl_ms), now_ms, if_newer)
        return True

    def delete(self, key: str) -> None:
        """Remove ``key`` here (replicas follow after their lag)."""
        self.store.pop(key, None)

    def incr(self, key: str, by: int, now_ms: float, ttl_ms: float) -> int:
        """Atomic increment (one operation on the node, like Redis ``INCRBY``)."""
        held = self.get(key, now_ms)
        value = (int(held.value) if held else 0) + by
        self.store[key] = Entry(str(value), (held.version + 1) if held else 1, now_ms + ttl_ms)
        return value

    def add_replica(self, lag_ms: float, now_ms: float) -> Replica:
        """Attach a read replica that starts as a snapshot of this node."""
        replica = Replica(f"{self.name}-r{len(self.replicas) + 1}", self.load.capacity_per_s, self.load.max_queue_ms,
                          lag_ms)
        replica.store = {k: Entry(e.value, e.version, e.expires_at) for k, e in self.store.items()
                         if e.expires_at > now_ms}
        self.replicas.append(replica)
        return replica


class Replica:
    """A read replica that applies the primary's writes ``lag_ms`` later."""

    def __init__(self, name: str, capacity_per_s: float, max_queue_ms: float, lag_ms: float) -> None:
        """Create an empty replica."""
        self.name = name
        self.load = ShardLoad(capacity_per_s, max_queue_ms)
        self.lag_ms = lag_ms
        self.store: dict[str, Entry] = {}
        self._pending: deque[tuple[float, str, Entry, bool]] = deque()

    def ship(self, key: str, entry: Entry, now_ms: float, if_newer: bool) -> None:
        """Receive a write from the primary; it becomes visible ``lag_ms`` later."""
        self._pending.append((now_ms + self.lag_ms, key, entry, if_newer))

    def _apply(self, now_ms: float) -> None:
        while self._pending and self._pending[0][0] <= now_ms:
            _, key, entry, if_newer = self._pending.popleft()
            held = self.store.get(key)
            if not (if_newer and held is not None and held.version > entry.version):
                self.store[key] = entry

    def get(self, key: str, now_ms: float) -> Entry | None:
        """The entry as this replica has it now (possibly an older version)."""
        self._apply(now_ms)
        entry = self.store.get(key)
        if entry is not None and entry.expires_at <= now_ms:
            del self.store[key]
            return None
        return entry


class NearCache:
    """A small LRU of hot keys inside one application server, with a short TTL."""

    def __init__(self, ttl_ms: float, max_entries: int = 1_000) -> None:
        """Create an empty near cache."""
        self.ttl_ms = ttl_ms
        self.max_entries = max_entries
        self._data: OrderedDict[str, Entry] = OrderedDict()
        self.hits = 0
        self.misses = 0

    def get(self, key: str, now_ms: float) -> Entry | None:
        """A fresh entry, or None (and an expired one is dropped)."""
        entry = self._data.get(key)
        if entry is None or entry.expires_at <= now_ms:
            if entry is not None:
                del self._data[key]
            self.misses += 1
            return None
        self._data.move_to_end(key)
        self.hits += 1
        return entry

    def put(self, key: str, value: str, version: int, now_ms: float) -> None:
        """Keep ``key`` for ``ttl_ms``; evicts the least recently used entry when full."""
        self._data[key] = Entry(value, version, now_ms + self.ttl_ms)
        self._data.move_to_end(key)
        while len(self._data) > self.max_entries:
            self._data.popitem(last=False)

    def invalidate(self, key: str) -> None:
        """Drop ``key`` (for example when it is no longer hot)."""
        self._data.pop(key, None)

    def __len__(self) -> int:
        return len(self._data)


class SingleFlight:
    """Request coalescing on the model clock: one fetch per key in flight, every caller shares it.

    ``join`` returns the leader's ``(done_at, result)`` while the leader's fetch
    is still in flight; the caller then waits until ``done_at`` and returns the
    same result instead of sending its own request to the shard.
    """

    def __init__(self) -> None:
        """No flights."""
        self._flights: dict[str, tuple[float, object]] = {}
        self.coalesced = 0

    def join(self, key: str, now_ms: float):
        """The in-flight ``(done_at, result)`` for ``key``, or None."""
        flight = self._flights.get(key)
        if flight is not None and flight[0] > now_ms:
            self.coalesced += 1
            return flight
        return None

    def start(self, key: str, done_at: float, result: object) -> None:
        """Record a fetch that completes at ``done_at``."""
        self._flights[key] = (done_at, result)
        if len(self._flights) > 10_000:  # forget finished flights now and then
            self._flights = {k: f for k, f in self._flights.items() if f[0] > done_at - 1_000}


class Origin:
    """The database behind the cache: the current version of every key and when each was written."""

    def __init__(self) -> None:
        """Every key exists at version 1, written at time 0."""
        self._written: dict[str, list[float]] = {}  # key -> write time of version 1, 2, ...
        self.reads = 0
        self.writes = 0

    def version(self, key: str) -> int:
        """The current version of ``key``."""
        return len(self._written.get(key, ())) or 1

    def read(self, key: str) -> tuple[str, int]:
        """``(value, version)`` as the database has it now."""
        self.reads += 1
        v = self.version(key)
        return f"{key}:v{v}", v

    def write(self, key: str, now_ms: float) -> tuple[str, int]:
        """Write a new version of ``key``; returns ``(value, version)``."""
        self.writes += 1
        history = self._written.setdefault(key, [0.0])
        history.append(now_ms)
        return f"{key}:v{len(history)}", len(history)

    def staleness_ms(self, key: str, version: int, now_ms: float) -> float:
        """How long ago the version after ``version`` was written (0 when ``version`` is current)."""
        history = self._written.get(key)
        if history is None or version >= len(history):
            return 0.0
        return now_ms - history[version]  # history[version] is when version + 1 was written


class KeyRateLimiter:
    """A token bucket per ``(client, key)``: one abusive client cannot monopolise a key's shard.

    Limiting per key alone would also refuse the honest readers of a
    celebrity key; limiting per client alone would miss a client that spreads
    a normal rate but hammers one key. The pair is what an abuser has in
    common across its requests.
    """

    def __init__(self, rate_per_s: float, burst: float, max_buckets: int = 100_000) -> None:
        """``rate_per_s`` tokens per second, at most ``burst`` saved up."""
        self.rate_per_s = rate_per_s
        self.burst = burst
        self.max_buckets = max_buckets
        self._buckets: OrderedDict[tuple[str, str], tuple[float, float]] = OrderedDict()
        self.limited = 0

    def allow(self, client: str, key: str, now_ms: float) -> bool:
        """Take one token for ``(client, key)``; False when the bucket is empty."""
        tokens, last = self._buckets.pop((client, key), (self.burst, now_ms))
        tokens = min(self.burst, tokens + (now_ms - last) / 1000 * self.rate_per_s)
        ok = tokens >= 1
        self._buckets[(client, key)] = (tokens - 1 if ok else tokens, now_ms)
        if len(self._buckets) > self.max_buckets:
            self._buckets.popitem(last=False)
        if not ok:
            self.limited += 1
        return ok
