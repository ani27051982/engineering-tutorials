"""Caching the answers for short prefixes at the edge (CDN) and in the browser.

Keystroke traffic is extremely concentrated on short prefixes: every search
starts with one of a few dozen one-character prefixes and one of about a
thousand two-character ones. Their answers barely change between index
builds, so an edge cache (a CDN point of presence, or a cache in front of
the service) can answer a large share of all keystrokes without touching
the shards at all. The price is **bounded staleness**: an answer can be up
to one TTL old.

The TTL shrinks as the prefix grows (:data:`DEFAULT_TTLS_MS`): a one-letter
prefix is asked constantly and changes rarely, a four-letter one is asked
rarely and would mostly expire unused, so it is not cached at the edge at all.
The same rule produces the ``Cache-Control`` header (:func:`cache_control`)
so browsers and CDNs follow it without extra configuration.

Two rules keep the cache safe:

* **Personalised answers are never stored in a shared cache.** An answer
  that contains a user's own history is marked ``private`` and bypasses
  :class:`EdgeCache` (otherwise the next user typing the same letters would
  see someone else's searches; see
  ``test_personalized_response_is_never_cached_at_the_shared_edge``).
* **A takedown purges.** When a term is blocked at query time, cached answers
  that contain it are purged at once (:meth:`EdgeCache.purge_where`), the way
  a CDN purges by surrogate key or cache tag, instead of waiting for the TTL.
  An answer that was computed before the purge and arrives after it is not
  stored (:attr:`EdgeCache.generation`), or it would bring the term back.

A **partial** answer (a shard was missing) is not stored either: it would
outlive the outage by a whole TTL.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import threading
from collections import OrderedDict
from collections.abc import Callable, Hashable, Mapping
from dataclasses import dataclass
from typing import Any

from autocomplete.clock import Clock

#: Edge/browser TTL by prefix length; longer prefixes are not cached at the edge.
DEFAULT_TTLS_MS: Mapping[int, int] = {1: 300_000, 2: 120_000, 3: 60_000}


def edge_ttl_ms(prefix: str, personalized: bool = False, ttls: Mapping[int, int] = DEFAULT_TTLS_MS) -> int:
    """TTL for the answer to ``prefix`` in a *shared* cache; 0 means do not store it there."""
    if personalized or not prefix:
        return 0
    return ttls.get(len(prefix), 0)


def cache_control(prefix: str, personalized: bool = False, ttls: Mapping[int, int] = DEFAULT_TTLS_MS,
                  storable: bool = True) -> str:
    """The ``Cache-Control`` header for an answer to ``prefix``.

    ``personalized`` means that the request named a user, even if no history
    row matched: the same request may match one after the user's next search.
    ``storable=False`` is for an answer that is already out of date or partial.
    """
    if not storable:
        return "no-store"
    if personalized:
        return "private, max-age=0"  # no shared cache may store it, and the browser must ask again
    ttl = edge_ttl_ms(prefix, False, ttls)
    if not ttl:
        return "public, max-age=0"
    return f"public, max-age={ttl // 1000}"


@dataclass
class EdgeStats:
    """What the cache did; ``hits / (hits + misses)`` is the hit ratio."""

    hits: int = 0
    misses: int = 0
    expired: int = 0
    stores: int = 0
    evictions: int = 0
    purged: int = 0
    bypassed: int = 0

    def hit_ratio(self) -> float:
        """Share of lookups answered from the cache."""
        total = self.hits + self.misses
        return self.hits / total if total else 0.0


class EdgeCache:
    """A TTL + LRU cache of whole suggestion answers. Thread-safe.

    The service keys it by ``(prefix, fuzzy)``: ten rows are stored and cut to
    the ``k`` a request asks for.
    """

    def __init__(self, clock: Clock, ttls: Mapping[int, int] = DEFAULT_TTLS_MS, capacity: int = 10_000) -> None:
        """Entries live for ``ttls[len(prefix)]`` ms; at most ``capacity`` are kept (least recently used out)."""
        if capacity < 1:
            raise ValueError("capacity must be positive")
        self.clock = clock
        self.ttls = dict(ttls)
        self.capacity = capacity
        self.stats = EdgeStats()
        self._data: OrderedDict[Hashable, tuple[int, Any]] = OrderedDict()
        self._lock = threading.Lock()
        self.generation = 0  # purges so far; see put()

    def ttl_for(self, prefix: str, personalized: bool = False) -> int:
        """TTL this cache uses for ``prefix`` (0: not cached)."""
        return edge_ttl_ms(prefix, personalized, self.ttls)

    def get(self, key: Hashable) -> Any | None:
        """The cached value, or None on a miss (an expired entry counts as a miss and is dropped)."""
        now = self.clock.now_ms()
        with self._lock:
            entry = self._data.get(key)
            if entry is not None and entry[0] > now:
                self._data.move_to_end(key)
                self.stats.hits += 1
                return entry[1]
            if entry is not None:
                del self._data[key]
                self.stats.expired += 1
            self.stats.misses += 1
            return None

    def put(self, key: Hashable, value: Any, ttl_ms: int, generation: int | None = None) -> bool:
        """Store ``value`` for ``ttl_ms``; a TTL of 0 stores nothing. Returns True if stored.

        ``generation`` is :attr:`generation` as it was before ``value`` was
        computed: if there was a purge since then, the value may hold what the
        purge removed, and it is not stored.
        """
        if ttl_ms <= 0:
            return False
        expires = self.clock.now_ms() + ttl_ms
        with self._lock:
            if generation is not None and generation != self.generation:
                return False
            self._data[key] = (expires, value)
            self._data.move_to_end(key)
            self.stats.stores += 1
            while len(self._data) > self.capacity:
                self._data.popitem(last=False)
                self.stats.evictions += 1
        return True

    def bypass(self) -> None:
        """Count a request that must not use the shared cache (a personalised answer)."""
        with self._lock:
            self.stats.bypassed += 1

    def purge_where(self, predicate: Callable[[Hashable, Any], bool]) -> int:
        """Drop every entry for which ``predicate(key, value)`` is true; return how many (a tag purge)."""
        with self._lock:
            self.generation += 1
            doomed = [k for k, (_, v) in self._data.items() if predicate(k, v)]
            for k in doomed:
                del self._data[k]
            self.stats.purged += len(doomed)
        return len(doomed)

    def clear(self) -> int:
        """Drop everything (a full purge); return how many entries there were."""
        with self._lock:
            self.generation += 1
            n = len(self._data)
            self._data.clear()
            self.stats.purged += n
        return n

    def __len__(self) -> int:
        with self._lock:
            return len(self._data)
