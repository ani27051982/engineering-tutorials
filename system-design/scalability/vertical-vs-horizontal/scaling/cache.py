"""A node-local LRU cache with a TTL, the cache every app replica keeps in its own memory.

On one big box there is one cache, so every product is cached once and every
request can hit it. Split the same memory over N replicas behind a round-robin
load balancer and every replica caches the same hot products (N copies), each
replica sees only 1/N of the requests for a product, so its entry expires
(TTL) more often before it is used again, and a write must invalidate N
copies. Route by product id instead (consistent hashing) and each product is
cached on one replica again. Example 2 measures all three effects with this
class.

Time comes from an injected clock (milliseconds), so tests and the simulation
are deterministic.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import threading
from collections import OrderedDict
from typing import Any


class LocalCache:
    """LRU with a per-entry TTL. Thread-safe; counts hits, misses, evictions and expiries."""

    def __init__(self, capacity: int, ttl_ms: float, clock) -> None:
        """``capacity`` entries at most; entries older than ``ttl_ms`` are misses."""
        if capacity < 0 or ttl_ms <= 0:
            raise ValueError("capacity must be >= 0 and ttl_ms > 0")
        self.capacity = capacity
        self.ttl_ms = ttl_ms
        self.clock = clock
        self._data: OrderedDict[str, tuple[float, Any]] = OrderedDict()
        self._lock = threading.Lock()
        self.hits = self.misses = self.evictions = self.expired = self.invalidations = 0

    def get(self, key: str) -> Any | None:
        """The cached value, or None on a miss (absent or older than the TTL)."""
        now = self.clock.now_ms()
        with self._lock:
            item = self._data.get(key)
            if item is None:
                self.misses += 1
                return None
            stored_at, value = item
            if now - stored_at >= self.ttl_ms:
                del self._data[key]
                self.expired += 1
                self.misses += 1
                return None
            self._data.move_to_end(key)
            self.hits += 1
            return value

    def put(self, key: str, value: Any) -> None:
        """Store ``value`` now; evicts the least recently used entry when full."""
        if self.capacity == 0:
            return
        now = self.clock.now_ms()
        with self._lock:
            self._data[key] = (now, value)
            self._data.move_to_end(key)
            while len(self._data) > self.capacity:
                self._data.popitem(last=False)
                self.evictions += 1

    def invalidate(self, key: str) -> bool:
        """Drop ``key``; True if it was cached (a coordination message that did work)."""
        with self._lock:
            self.invalidations += 1
            return self._data.pop(key, None) is not None

    def clear(self) -> None:
        """Forget everything (a restarted node starts cold)."""
        with self._lock:
            self._data.clear()

    def keys(self) -> list[str]:
        """The cached keys, least recently used first (expired ones included until looked up)."""
        with self._lock:
            return list(self._data)

    def __len__(self) -> int:
        with self._lock:
            return len(self._data)

    def __contains__(self, key: str) -> bool:
        with self._lock:
            return key in self._data

    @property
    def hit_rate(self) -> float:
        """Hits over lookups (0.0 before the first lookup)."""
        total = self.hits + self.misses
        return self.hits / total if total else 0.0
