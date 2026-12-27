"""Example 3: TTL (time-to-live) cache with an injected clock.

Idea: every entry carries a deadline. After it, the entry is treated as gone,
so a cache never serves data older than the TTL (plus the jitter, see below).
TTL is how most caches bound staleness when nobody tells them that the source
data changed.

Two ways to remove expired entries, and this cache uses both:

* lazy: ``get`` notices an expired entry and drops it (cheap, but an expired
  entry that is never read again would sit in memory forever);
* active: :meth:`TTLCache.purge_expired` sweeps everything (what Redis does
  with its periodic sampling). It looks at every entry, so ``put`` does not
  call it: a full cache only checks the few entries it would evict next.

Optional jitter spreads deadlines out. If 10,000 keys are written at the same
moment with the same TTL, they all expire at the same moment too and the
database takes 10,000 misses at once. Adding up to +/-10% random jitter turns
that spike into a ramp. The price: an entry can live up to 10% longer than the
TTL.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import itertools
import random
import threading
from collections import OrderedDict
from collections.abc import Hashable, Iterable
from dataclasses import dataclass
from typing import Any

from caching.clock import Clock, SystemClock
from caching.stats import CacheStats

#: How many entries at the LRU end a full cache checks for expiry before it
#: evicts a live one. A fixed number keeps ``put`` O(1).
EXPIRY_CHECKS = 8


@dataclass
class _Entry:
    value: Any
    expires_at: float


class TTLCache:
    """Cache whose entries expire ``ttl`` seconds after they were written.

    An entry is expired when ``now >= expires_at``: at the deadline itself it
    is already gone (see test_ttl_entry_is_expired_exactly_at_deadline).

    ``max_entries`` (optional) adds LRU eviction on top, because a TTL alone
    does not bound memory: a burst of writes can still fill the heap before
    anything expires.
    """

    def __init__(
        self,
        ttl: float,
        clock: Clock | None = None,
        max_entries: int | None = None,
        jitter: float = 0.0,
        seed: int = 0,
    ) -> None:
        """Create a cache.

        Args:
            ttl: default lifetime of an entry in seconds (> 0).
            clock: time source; defaults to the real monotonic clock.
            max_entries: optional capacity, enforced with LRU eviction.
            jitter: fraction in [0, 1); each TTL is scaled by a random factor
                in ``[1 - jitter, 1 + jitter]``.
            seed: seed for the jitter so that tests are reproducible.
        """
        if ttl <= 0:
            raise ValueError("ttl must be positive")
        if not 0.0 <= jitter < 1.0:
            raise ValueError("jitter must be in [0, 1)")
        if max_entries is not None and max_entries <= 0:
            raise ValueError("max_entries must be positive")
        self.ttl = ttl
        self.max_entries = max_entries
        self.jitter = jitter
        self.stats = CacheStats()
        self._clock = clock or SystemClock()
        self._rng = random.Random(seed)
        self._data: OrderedDict[Hashable, _Entry] = OrderedDict()
        self._lock = threading.RLock()

    def _lifetime(self, ttl: float | None) -> float:
        base = self.ttl if ttl is None else ttl
        if base <= 0:
            raise ValueError("ttl must be positive")
        if self.jitter:
            base *= self._rng.uniform(1 - self.jitter, 1 + self.jitter)
        return base

    def put(self, key: Hashable, value: Any, ttl: float | None = None) -> None:
        """Store ``value``; it expires after ``ttl`` (or the default TTL)."""
        with self._lock:
            expires_at = self._clock.now() + self._lifetime(ttl)
            if key in self._data:
                self._data.move_to_end(key)
            elif self.max_entries is not None and len(self._data) >= self.max_entries:
                # Prefer throwing away something already dead over a live entry,
                # but look only at the next few victims: sweeping the whole
                # cache here would make every put into a full cache O(n).
                if not self._drop_expired(itertools.islice(self._data.items(), EXPIRY_CHECKS)):
                    self._data.popitem(last=False)
                    self.stats.evictions += 1
            self._data[key] = _Entry(value, expires_at)

    def get(self, key: Hashable, default: Any = None) -> Any:
        """Return the live value for ``key`` or ``default`` (missing or expired)."""
        with self._lock:
            entry = self._data.get(key)
            if entry is None:
                self.stats.misses += 1
                return default
            if self._clock.now() >= entry.expires_at:
                del self._data[key]
                self.stats.expirations += 1
                self.stats.misses += 1
                return default
            self._data.move_to_end(key)
            self.stats.hits += 1
            return entry.value

    def peek(self, key: Hashable, default: Any = None) -> Any:
        """The live value without changing recency or stats, or ``default``."""
        with self._lock:
            entry = self._data.get(key)
            return default if entry is None or self._clock.now() >= entry.expires_at else entry.value

    def keys(self) -> list[Hashable]:
        """Keys from least to most recently used, including expired ones not yet purged."""
        with self._lock:
            return list(self._data)

    def ttl_remaining(self, key: Hashable) -> float | None:
        """Seconds until ``key`` expires, or None if it is missing or expired."""
        with self._lock:
            entry = self._data.get(key)
            if entry is None:
                return None
            remaining = entry.expires_at - self._clock.now()
            return remaining if remaining > 0 else None

    def delete(self, key: Hashable) -> bool:
        """Remove ``key`` now. Returns True if it was present (even if expired)."""
        with self._lock:
            return self._data.pop(key, None) is not None

    def purge_expired(self) -> int:
        """Actively drop every expired entry. Returns how many were removed."""
        with self._lock:
            return self._drop_expired(self._data.items())

    def _drop_expired(self, candidates: Iterable[tuple[Hashable, _Entry]]) -> int:
        now = self._clock.now()
        dead = [k for k, e in candidates if now >= e.expires_at]
        for k in dead:
            del self._data[k]
        self.stats.expirations += len(dead)
        return len(dead)

    def __contains__(self, key: object) -> bool:
        """True only for a live (unexpired) entry. Does not touch stats."""
        with self._lock:
            entry = self._data.get(key)  # type: ignore[arg-type]
            return entry is not None and self._clock.now() < entry.expires_at

    def __len__(self) -> int:
        """Number of stored entries, including expired ones not yet purged."""
        with self._lock:
            return len(self._data)
