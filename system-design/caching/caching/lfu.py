"""Example 2: LFU (least frequently used) cache in O(1).

Idea: evict the entry with the fewest uses. LFU keeps "always popular" items
(a home page, a top product) even when a one-off scan touches many other keys,
something LRU handles badly: a single full scan flushes an LRU cache.

The weakness is the mirror image: an item that was hot yesterday keeps a high
count and squats in the cache ("cache pollution"). Real systems therefore use
aged or windowed variants (W-TinyLFU in Caffeine, LFU with decay in Redis).

O(1) design (Shah, Mitra and Matani, 2010):

* ``_values``: key -> value
* ``_freq``: key -> use count
* ``_buckets``: count -> OrderedDict of keys with that count, oldest first
* ``_min_freq``: the smallest count that has any keys

Ties between keys with the same count are broken by recency (least recently
used goes first), which is what the OrderedDict per bucket gives us.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import threading
from collections import OrderedDict, defaultdict
from collections.abc import Hashable
from typing import Any

from caching.lru import EvictionHook
from caching.stats import CacheStats

_MISSING = object()


class LFUCache:
    """Fixed-capacity cache that evicts the least frequently used entry.

    A new key starts with count 1. ``get`` and ``put`` on an existing key both
    add one. Thread-safe through one internal lock, like :class:`LRUCache`.
    """

    def __init__(self, capacity: int, on_evict: EvictionHook | None = None) -> None:
        """Create an empty cache holding at most ``capacity`` entries."""
        if capacity <= 0:
            raise ValueError("capacity must be positive")
        self.capacity = capacity
        self.stats = CacheStats()
        self._values: dict[Hashable, Any] = {}
        self._freq: dict[Hashable, int] = {}
        self._buckets: defaultdict[int, OrderedDict[Hashable, None]] = defaultdict(OrderedDict)
        self._min_freq = 0
        self._on_evict = on_evict
        self._lock = threading.RLock()

    def _touch(self, key: Hashable) -> None:
        """Move ``key`` from its count bucket to the next one up."""
        count = self._freq[key]
        bucket = self._buckets[count]
        del bucket[key]
        if not bucket:
            del self._buckets[count]
            # Only the bucket we just emptied can have been the minimum, and
            # the key moved to count + 1, so that is the new minimum.
            if self._min_freq == count:
                self._min_freq = count + 1
        self._freq[key] = count + 1
        self._buckets[count + 1][key] = None

    def get(self, key: Hashable, default: Any = None) -> Any:
        """Return the value for ``key`` and count a use, or ``default`` on a miss."""
        with self._lock:
            value = self._values.get(key, _MISSING)
            if value is _MISSING:
                self.stats.misses += 1
                return default
            self._touch(key)
            self.stats.hits += 1
            return value

    def put(self, key: Hashable, value: Any) -> None:
        """Insert or overwrite ``key``. A full cache first evicts the least used key."""
        with self._lock:
            if key in self._values:
                # Updating must not evict anything: the key count stays the
                # same. See test_lfu_update_at_capacity_does_not_evict.
                self._values[key] = value
                self._touch(key)
                return
            if len(self._values) >= self.capacity:
                self._evict()
            self._values[key] = value
            self._freq[key] = 1
            self._buckets[1][key] = None
            self._min_freq = 1  # a brand-new key always has the lowest count

    def _evict(self) -> None:
        bucket = self._buckets[self._min_freq]
        victim = next(iter(bucket))  # least recent among least frequent
        # Hook first, as in LRUCache: if saving the entry fails, it stays.
        if self._on_evict is not None:
            self._on_evict(victim, self._values[victim])
        del bucket[victim]
        if not bucket:
            del self._buckets[self._min_freq]
        del self._values[victim]
        del self._freq[victim]
        self.stats.evictions += 1

    def delete(self, key: Hashable) -> bool:
        """Remove ``key``. Returns True if it was present."""
        with self._lock:
            if key not in self._values:
                return False
            count = self._freq.pop(key)
            del self._values[key]
            bucket = self._buckets[count]
            del bucket[key]
            if not bucket:
                del self._buckets[count]
                if self._min_freq == count:
                    # Rare path (explicit delete), so an O(#buckets) scan is fine.
                    self._min_freq = min(self._buckets, default=0)
            return True

    def frequency(self, key: Hashable) -> int:
        """Use count of ``key`` (0 when absent). Does not count as a use."""
        with self._lock:
            return self._freq.get(key, 0)

    def keys(self) -> list[Hashable]:
        """Keys in eviction order: lowest count first, older first within a count."""
        with self._lock:
            return [k for count in sorted(self._buckets) for k in self._buckets[count]]

    def __contains__(self, key: object) -> bool:
        with self._lock:
            return key in self._values

    def __len__(self) -> int:
        with self._lock:
            return len(self._values)
