"""Example 1: LRU (least recently used) cache.

Idea: when the cache is full, throw away the entry that has gone unused for the
longest time. It bets that recently used data will be used again soon
(temporal locality), which holds for most user-facing workloads.

Implementation: :class:`collections.OrderedDict` is a hash map plus a doubly
linked list, which is exactly the textbook LRU structure. ``move_to_end`` and
``popitem(last=False)`` are both O(1), so ``get`` and ``put`` are O(1).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import threading
from collections import OrderedDict
from collections.abc import Callable, Hashable
from typing import Any

from caching.stats import CacheStats

#: Signature of the eviction hook: ``on_evict(key, value)``.
EvictionHook = Callable[[Hashable, Any], None]

# A private sentinel lets callers cache ``None`` as a real value. Using
# ``None`` to mean "missing" is a classic bug: a cached None looks like a miss,
# so the database gets hit on every request for that key.
_MISSING = object()


class LRUCache:
    """Fixed-capacity cache that evicts the least recently used entry.

    Both ``get`` and ``put`` count as a "use". Every public method takes an
    internal lock, so one instance can be shared by the threads of an HTTP
    server. The lock is coarse on purpose: a cache operation is a few
    dictionary operations, far shorter than the time a finer-grained scheme
    would spend on bookkeeping.
    """

    def __init__(self, capacity: int, on_evict: EvictionHook | None = None) -> None:
        """Create an empty cache that holds at most ``capacity`` entries.

        ``on_evict`` is called (under the lock) with each entry pushed out to
        make room. :class:`caching.write_policies.WriteBackCache` uses it to
        save dirty data before it is lost. If it raises, nothing is evicted:
        the entry stays and the ``put`` that needed the room fails.
        """
        if capacity <= 0:
            raise ValueError("capacity must be positive")
        self.capacity = capacity
        self.stats = CacheStats()
        self._data: OrderedDict[Hashable, Any] = OrderedDict()
        self._on_evict = on_evict
        self._lock = threading.RLock()

    def get(self, key: Hashable, default: Any = None) -> Any:
        """Return the value for ``key`` and mark it most recently used, or ``default``."""
        with self._lock:
            value = self._data.get(key, _MISSING)
            if value is _MISSING:
                self.stats.misses += 1
                return default
            # Forgetting this line turns the cache into FIFO; see the
            # regression test test_lru_get_refreshes_recency.
            self._data.move_to_end(key)
            self.stats.hits += 1
            return value

    def put(self, key: Hashable, value: Any) -> None:
        """Insert or overwrite ``key``; evict the least recently used entry if full."""
        with self._lock:
            if key in self._data:
                # An update is a use, and it never needs an eviction.
                self._data.move_to_end(key)
                self._data[key] = value
                return
            if len(self._data) >= self.capacity:
                old_key = next(iter(self._data))
                # The hook runs before the entry leaves: it may be the only
                # copy of an unsaved write, and saving it can fail.
                if self._on_evict is not None:
                    self._on_evict(old_key, self._data[old_key])
                del self._data[old_key]
                self.stats.evictions += 1
            self._data[key] = value

    def delete(self, key: Hashable) -> bool:
        """Remove ``key``. Returns True if it was present. Not counted as an eviction."""
        with self._lock:
            return self._data.pop(key, _MISSING) is not _MISSING

    def peek(self, key: Hashable, default: Any = None) -> Any:
        """Read without changing recency or stats (useful for tests and debugging)."""
        with self._lock:
            return self._data.get(key, default)

    def keys(self) -> list[Hashable]:
        """Keys from least to most recently used (the next victim comes first)."""
        with self._lock:
            return list(self._data.keys())

    def __contains__(self, key: object) -> bool:
        with self._lock:
            return key in self._data

    def __len__(self) -> int:
        with self._lock:
            return len(self._data)
