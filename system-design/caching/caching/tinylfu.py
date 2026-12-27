"""Admission policy: TinyLFU (a count-min sketch) in front of an LRU cache.

LRU decides *what to evict*; it never asks *whether a new key deserves a
slot at all*. Every miss is inserted and pushes something out, so a scan of
one-off keys flushes the hot set. LFU resists scans but keeps a full counter
per key and adapts slowly when popularity shifts.

TinyLFU (Einziger, Friedman and Manes, "TinyLFU: A Highly Efficient Cache
Admission Policy", 2017) adds a cheap admission filter:

1. Every access increments the key's counter in a *count-min sketch*: a
   small 2-D array of counters (``depth`` rows of ``width`` counters). A key
   maps to one counter per row; its estimated frequency is the minimum of
   those counters. Collisions can only make an estimate too high, never too
   low, and taking the minimum keeps the error small.
2. When the cache is full, the newcomer (candidate) is admitted only if its
   estimated frequency is *higher* than that of the entry LRU would evict
   (victim). A key seen once loses against an established key, so a short scan
   passes through without displacing anything. A long scan of different keys
   fills the small sketch: many keys then share each counter, a key seen once
   is estimated at several uses, and some of them get in. A wider sketch
   (Caffeine has four times as many counters per entry) lets fewer in.
3. Ageing: when ``sample_size`` increments are counted every counter is halved,
   so old popularity fades and the sketch follows a changing workload. The
   number of increments is halved too, so after the first time this happens
   every ``sample_size / 2`` accesses. Counters are capped at 15, as if they
   were 4 bits wide (Caffeine packs 16 of them into one 64-bit word; here they
   are plain Python integers, which take more memory).

``window_fraction`` > 0 gives W-TinyLFU, the policy of Java's Caffeine: new
keys first enter a small LRU "window" (1% by default in Caffeine) and only
face the admission filter when they leave it. This lets a burst of new but
genuinely popular keys build up frequency before being judged.

Memory: the sketch costs about ``depth * width`` small counters, a few bytes
per cached entry when they are packed, far less than LFU's per-key count and
linked lists.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import hashlib
import threading
from collections import OrderedDict
from collections.abc import Hashable
from typing import Any

from caching.stats import CacheStats

_MISSING = object()
_COUNTER_MAX = 15  # a 4-bit counter


def stable_hash64(key: Hashable) -> int:
    """64-bit hash that is the same in every process.

    Python's built-in ``hash()`` of a ``str`` is randomised per process
    (PYTHONHASHSEED), so a sketch indexed by it would give different hit
    ratios on every run and could not be shared between processes; see
    test_sketch_hash_is_stable_across_processes.
    """
    data = key if isinstance(key, bytes) else (key if isinstance(key, str) else repr(key)).encode()
    return int.from_bytes(hashlib.blake2b(data, digest_size=8).digest(), "big")


class CountMinSketch:
    """Approximate frequency counter with periodic halving (ageing)."""

    def __init__(self, width: int, depth: int = 4, sample_size: int | None = None) -> None:
        """Create ``depth`` rows of ``width`` counters (``width`` rounded up to a power of two).

        The first halving comes after ``sample_size`` increments, the next
        ones after half as many each (see :meth:`reset`); TinyLFU uses about
        10 x the cache capacity. None disables ageing.
        """
        if width <= 0 or depth <= 0:
            raise ValueError("width and depth must be positive")
        self.width = 1 << (width - 1).bit_length()
        self.depth = depth
        self.sample_size = sample_size
        self._mask = self.width - 1
        self._rows = [[0] * self.width for _ in range(depth)]
        self.additions = 0  # increments the counters still hold (halved with them)
        self.resets = 0

    def _indexes(self, key: Hashable) -> list[int]:
        # Double hashing (Kirsch and Mitzenmacher): row i uses h1 + i * h2.
        # One strong 64-bit hash gives all ``depth`` positions.
        h = stable_hash64(key)
        h1, h2 = h & 0xFFFFFFFF, (h >> 32) | 1
        return [(h1 + i * h2) & self._mask for i in range(self.depth)]

    def estimate(self, key: Hashable) -> int:
        """Estimated count of ``key``: never below the true count since the last halving."""
        return min(row[i] for row, i in zip(self._rows, self._indexes(key)))

    def increment(self, key: Hashable) -> None:
        """Count one access of ``key``; halve every counter after ``sample_size`` additions."""
        for row, i in zip(self._rows, self._indexes(key)):
            if row[i] < _COUNTER_MAX:
                row[i] += 1
        self.additions += 1
        if self.sample_size is not None and self.additions >= self.sample_size:
            self.reset()

    def reset(self) -> None:
        """Halve every counter (integer division), the TinyLFU ageing step.

        ``additions`` is halved with them, as in the paper: the sketch still
        holds half of the sample, so the next half fills it up again.
        """
        for row in self._rows:
            for i, v in enumerate(row):
                row[i] = v >> 1
        self.additions //= 2
        self.resets += 1


class TinyLFUCache:
    """LRU cache with a TinyLFU admission filter (W-TinyLFU when ``window_fraction`` > 0).

    Same interface as :class:`caching.lru.LRUCache`: ``get``, ``put``,
    ``delete``, ``peek``, ``keys``, ``len``, ``in`` and ``stats``. Only ``get``
    counts an access in the sketch: in cache-aside a miss is followed by a
    ``put`` of the same key, and counting both would double every miss.
    """

    def __init__(self, capacity: int, window_fraction: float = 0.0, sample_factor: int = 10,
                 depth: int = 4) -> None:
        """Create a cache for ``capacity`` entries.

        Args:
            capacity: total entries (window plus main).
            window_fraction: share of ``capacity`` given to the admission
                window; 0 means plain TinyLFU in front of one LRU.
            sample_factor: the sketch is halved after ``sample_factor * capacity``
                accesses, and then every half of that.
            depth: rows of the count-min sketch.
        """
        if capacity <= 0:
            raise ValueError("capacity must be positive")
        if not 0.0 <= window_fraction < 1.0:
            raise ValueError("window_fraction must be in [0, 1)")
        self.capacity = capacity
        self.window_capacity = round(capacity * window_fraction) if window_fraction else 0
        if window_fraction and self.window_capacity == 0:
            self.window_capacity = 1
        self.main_capacity = capacity - self.window_capacity
        if self.main_capacity <= 0:
            raise ValueError("capacity too small for this window")
        # One counter per entry per row, but never fewer than 64: a tiny sketch
        # is all collisions and every key looks popular. More counters per
        # entry would cost memory and resist long scans better.
        self.sketch = CountMinSketch(max(64, capacity), depth, sample_size=sample_factor * capacity)
        self.stats = CacheStats()
        self.admitted = 0  # candidates that won against a victim
        self.rejected = 0  # candidates turned away by the filter
        self._window: OrderedDict[Hashable, Any] = OrderedDict()
        self._main: OrderedDict[Hashable, Any] = OrderedDict()
        self._lock = threading.RLock()

    def get(self, key: Hashable, default: Any = None) -> Any:
        """Count the access in the sketch, then look in the window and the main LRU."""
        with self._lock:
            self.sketch.increment(key)
            for segment in (self._window, self._main):
                value = segment.get(key, _MISSING)
                if value is not _MISSING:
                    segment.move_to_end(key)
                    self.stats.hits += 1
                    return value
            self.stats.misses += 1
            return default

    def put(self, key: Hashable, value: Any) -> None:
        """Insert or update ``key``. A new key may be refused by the admission filter."""
        with self._lock:
            for segment in (self._window, self._main):
                if key in segment:
                    segment[key] = value
                    segment.move_to_end(key)
                    return
            if self.window_capacity:
                self._window[key] = value
                if len(self._window) <= self.window_capacity:
                    return
                key, value = self._window.popitem(last=False)  # leaves the window: now a candidate
            self._offer_to_main(key, value)

    def _offer_to_main(self, candidate: Hashable, value: Any) -> None:
        if len(self._main) < self.main_capacity:
            self._main[candidate] = value
            return
        victim = next(iter(self._main))  # the LRU end
        # Strictly greater: on a tie the established entry stays. (Caffeine
        # also admits a small random share of ties so an attacker cannot pin
        # the cache with crafted keys; left out here to stay deterministic.)
        if self.sketch.estimate(candidate) > self.sketch.estimate(victim):
            del self._main[victim]
            self._main[candidate] = value
            self.admitted += 1
        else:
            self.rejected += 1
        self.stats.evictions += 1  # one entry (victim or candidate) left the cache

    def delete(self, key: Hashable) -> bool:
        """Remove ``key`` from whichever segment holds it."""
        with self._lock:
            for segment in (self._window, self._main):
                if segment.pop(key, _MISSING) is not _MISSING:
                    return True
            return False

    def peek(self, key: Hashable, default: Any = None) -> Any:
        """Read without counting an access."""
        with self._lock:
            value = self._window.get(key, _MISSING)
            if value is _MISSING:
                value = self._main.get(key, _MISSING)
            return default if value is _MISSING else value

    def keys(self) -> list[Hashable]:
        """Window keys then main keys, each from least to most recently used."""
        with self._lock:
            return [*self._window, *self._main]

    def __contains__(self, key: object) -> bool:
        with self._lock:
            return key in self._window or key in self._main

    def __len__(self) -> int:
        with self._lock:
            return len(self._window) + len(self._main)
