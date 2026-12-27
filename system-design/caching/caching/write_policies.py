"""Example 4: cache-aside vs write-through vs write-back.

All three put a cache in front of a database. They differ in who talks to the
database and when writes reach it:

=============  ==========================================  ===========================
Policy         Write path                                  Main risk
=============  ==========================================  ===========================
cache-aside    app writes the DB, then deletes the cache   brief stale reads
write-through  cache writes the DB, then itself, in sync   slower writes
write-back     cache only; DB later (flush or eviction)    data loss if the cache dies
=============  ==========================================  ===========================

:class:`FakeDatabase` counts every read and write so that the examples and the
golden regression files can show the cost of each policy in numbers.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import threading
from collections import Counter
from collections.abc import Callable, Hashable
from typing import Any

from caching.lru import LRUCache

_MISSING = object()


class FakeDatabase:
    """An in-memory "database" that counts reads and writes.

    ``on_read`` (optional) runs inside every read. Tests use it to simulate a
    slow query or to hold a read open until other threads have piled up behind
    it, which is how the stampede examples stay deterministic.
    """

    def __init__(
        self,
        initial: dict[Hashable, Any] | None = None,
        on_read: Callable[[Hashable], None] | None = None,
    ) -> None:
        """Create a database pre-loaded with ``initial`` (counters start at zero)."""
        self._rows: dict[Hashable, Any] = dict(initial or {})
        self._on_read = on_read
        self._lock = threading.Lock()
        self.reads = 0
        self.writes = 0
        self.reads_by_key: Counter[Hashable] = Counter()

    def read(self, key: Hashable) -> Any:
        """Return the row for ``key`` or None. Counts one read."""
        with self._lock:
            self.reads += 1
            # Only for rows that exist: a counter per id ever asked for would
            # grow for ever when clients ask for random ids.
            if key in self._rows:
                self.reads_by_key[key] += 1
        if self._on_read is not None:
            # Outside the lock: a slow query must not serialise unrelated reads.
            self._on_read(key)
        with self._lock:
            return self._rows.get(key)

    def write(self, key: Hashable, value: Any) -> None:
        """Insert or replace the row for ``key``. Counts one write."""
        with self._lock:
            self.writes += 1
            self._rows[key] = value

    def snapshot(self) -> dict[Hashable, Any]:
        """Copy of all rows, without counting a read (for assertions)."""
        with self._lock:
            return dict(self._rows)

    def counters(self) -> dict[str, int]:
        """``{"reads": n, "writes": m}`` for reports and golden files."""
        with self._lock:
            return {"reads": self.reads, "writes": self.writes}


class CacheAsideRepository:
    """Cache-aside (lazy loading): the application manages the cache itself.

    Read: try the cache; on a miss read the database and fill the cache.
    Write: write the database, then *delete* the cache entry.

    Why delete instead of updating the cache? Two writers A and B can finish
    their database writes in one order and their cache writes in the other,
    leaving the cache holding A's older value forever. Deleting is idempotent,
    so the next read simply reloads the winner from the database.

    This is the most common pattern (Memcached, Redis in front of SQL): the
    cache holds only what is actually read, and a cache outage can degrade to
    "slower" rather than "down", if the application treats a cache error as a
    miss. That is left out here: these caches live in the same process and
    have no connection to lose.
    """

    def __init__(self, db: FakeDatabase, cache: LRUCache) -> None:
        """Wire a database and a cache together."""
        self.db = db
        self.cache = cache

    def get(self, key: Hashable) -> Any:
        """Read through the cache, loading from the database on a miss."""
        value = self.cache.get(key, _MISSING)
        if value is not _MISSING:
            return value
        value = self.db.read(key)
        if value is not None:
            # Missing rows are not cached here. Caching "not found" (negative
            # caching) protects against floods of lookups for absent keys, but
            # needs a short TTL of its own; see the README.
            self.cache.put(key, value)
        return value

    def update(self, key: Hashable, value: Any) -> None:
        """Write the database first, then invalidate the cached copy."""
        self.db.write(key, value)
        self.cache.delete(key)


class WriteThroughCache:
    """Write-through: every write goes to the database and the cache together.

    The database is written first. If it fails the exception propagates and the
    cache is left untouched, so the cache never holds data the database lacks.
    Reads are read-through (a miss loads from the database).

    Pick it when reads right after writes must see the new value and the extra
    write latency is acceptable. The cost: you also cache data that is written
    but never read.

    One lock covers the database step and the cache step of a write, and of a
    fill after a miss. Without it, two writers could commit A then B but set
    the cache to B then A, and the cache would keep A for ever. One lock for
    all keys keeps the example short (a lock per key would let different keys
    proceed together); writers in several processes need a versioned set
    instead, see :mod:`caching.consistency`.
    """

    def __init__(self, db: FakeDatabase, cache: LRUCache) -> None:
        """Wire a database and a cache together."""
        self.db = db
        self.cache = cache
        self._lock = threading.RLock()

    def get(self, key: Hashable) -> Any:
        """Read-through: cache first, database on a miss."""
        value = self.cache.get(key, _MISSING)
        if value is not _MISSING:
            return value
        with self._lock:
            # Look again: while this thread waited for the lock, the one before
            # it may have loaded the key. ``peek``, because the miss is counted.
            value = self.cache.peek(key, _MISSING)
            if value is not _MISSING:
                return value
            value = self.db.read(key)
            if value is not None:
                self.cache.put(key, value)
            return value

    def put(self, key: Hashable, value: Any) -> None:
        """Write the database, then the cache, before returning."""
        with self._lock:
            self.db.write(key, value)
            self.cache.put(key, value)


class WriteBackCache:
    """Write-back (write-behind): writes stay in the cache and reach the DB later.

    A write only marks the entry dirty. Dirty entries are written when
    :meth:`flush` runs, when ``max_dirty`` is reached, or when the entry is
    evicted. Ten writes to one key between flushes cost one database write,
    which is why counters, view counts and game state often use this pattern.

    The price is durability: everything dirty is lost if the cache process
    dies before a flush (:meth:`crash` shows it).
    """

    def __init__(self, db: FakeDatabase, capacity: int, max_dirty: int | None = None) -> None:
        """Create a write-back cache of ``capacity`` entries over ``db``.

        ``max_dirty`` bounds how much unflushed data can be lost: reaching it
        triggers an automatic flush.
        """
        if max_dirty is not None and max_dirty <= 0:
            raise ValueError("max_dirty must be positive")
        self.db = db
        self.max_dirty = max_dirty
        self._dirty: set[Hashable] = set()
        self._lock = threading.RLock()
        # The eviction hook is the safety net: without it, an evicted dirty
        # entry would vanish without ever being saved. When the database
        # refuses the write, the hook raises and the entry stays, still dirty:
        # the call that needed the room fails, but no accepted write is lost.
        self.cache = LRUCache(capacity, on_evict=self._on_evict)

    def _on_evict(self, key: Hashable, value: Any) -> None:
        if key in self._dirty:
            self.db.write(key, value)
            self._dirty.discard(key)  # only now: a failed write must stay dirty

    def get(self, key: Hashable) -> Any:
        """Read from the cache, loading (clean) from the database on a miss."""
        with self._lock:
            value = self.cache.get(key, _MISSING)
            if value is not _MISSING:
                return value
            value = self.db.read(key)
            if value is not None:
                self.cache.put(key, value)
            return value

    def put(self, key: Hashable, value: Any) -> None:
        """Write to the cache only and mark the entry dirty."""
        with self._lock:
            self.cache.put(key, value)
            self._dirty.add(key)
            if self.max_dirty is not None and len(self._dirty) >= self.max_dirty:
                self.flush()

    def flush(self) -> int:
        """Write every dirty entry to the database. Returns how many were written."""
        with self._lock:
            # Sorted by repr so that the order of database writes, and so the
            # golden files, do not depend on set iteration order.
            written = 0
            for key in sorted(self._dirty, key=repr):
                self.db.write(key, self.cache.peek(key))
                written += 1
            self._dirty.clear()
            return written

    def dirty_keys(self) -> list[Hashable]:
        """Keys written to the cache but not yet to the database."""
        with self._lock:
            return sorted(self._dirty, key=repr)

    def crash(self) -> list[Hashable]:
        """Simulate the cache process dying: drop everything, return the lost keys."""
        with self._lock:
            lost = self.dirty_keys()
            self._dirty.clear()
            self.cache = LRUCache(self.cache.capacity, on_evict=self._on_evict)
            return lost
