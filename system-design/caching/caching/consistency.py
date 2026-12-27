"""Cache and database consistency: the invalidation races and their fixes.

A cache in front of a database is a second copy of the data, updated by
separate, non-atomic steps. Interleave those steps the wrong way and the
cache keeps an old value *after* the write finished, until the TTL expires
(which may be hours). The classic races:

1. **Delete before commit.** The writer deletes the key, a reader misses,
   reads the *old* row (not yet committed), fills the cache, then the writer
   commits. Fix: delete after the commit.
2. **Read-old-then-set (stale fill).** Even with delete after commit: a
   reader misses and reads the old row; the writer commits and deletes (the
   key is not there, so the delete does nothing); then the reader sets the
   old value it read earlier. Fixes, from weakest to strongest:

   * *delayed second delete*: delete again a little later (longer than a
     read-to-set takes). It shrinks the stale window but does not close it:
     a read slower than the delay still wins.
   * *versioned sets*: every row has a version; the invalidation leaves a
     small tombstone with the new version, and a fill is a compare-and-set
     that only lands if its version is not older than what the cache knows.
   * *leases* ("Scaling Memcache at Facebook", NSDI 2013): a miss hands out a
     lease token; a delete invalidates outstanding tokens; a set with a dead
     token is refused. Leases also stop thundering herds: only the holder
     fills the key, other readers wait or go to the database without filling.
     A lease must expire, or a holder that crashed leaves its key uncached.

3. **Set after update in the wrong order.** If writers *update* the cache
   instead of deleting (write-through, update-on-write), two writers can
   commit A then B but set B then A, leaving A cached. Fix: delete instead of
   set, or a versioned set.

Every actor below is a generator that ``yield``s between its steps, so a test
can choose the exact interleaving (a schedule such as ``["R", "R", "W", "W",
"R"]``) or :func:`explore` can try *all* interleavings and count how many end
with a stale cache. No threads and no sleeps: the races are reproduced
exactly, every time.

Consistency models named in the README: plain cache-aside is *eventually
consistent* (staleness bounded only by the TTL); versioned sets and leases
make the cache *monotonic* (it never goes back to an older version once a
newer one was committed and invalidated), which together with delete-after-
commit gives *read-your-writes* to the writer.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import itertools
from collections.abc import Callable, Generator, Hashable
from dataclasses import dataclass, field
from typing import Any

MISSING = object()

Step = Generator[str, None, Any]


class VersionedDatabase:
    """Rows with a version that grows by one on every committed write."""

    def __init__(self, rows: dict[Hashable, Any] | None = None) -> None:
        """Start every initial row at version 1."""
        self._rows: dict[Hashable, tuple[Any, int]] = {k: (v, 1) for k, v in (rows or {}).items()}
        self.reads = 0
        self.writes = 0

    def read(self, key: Hashable) -> tuple[Any, int]:
        """Return ``(value, version)``; ``(None, 0)`` for a missing row."""
        self.reads += 1
        return self._rows.get(key, (None, 0))

    def commit(self, key: Hashable, value: Any) -> int:
        """Write ``value`` and return its new version."""
        self.writes += 1
        _, version = self._rows.get(key, (None, 0))
        self._rows[key] = (value, version + 1)
        return version + 1

    def current(self, key: Hashable) -> tuple[Any, int]:
        """The committed row, without counting a read (for assertions)."""
        return self._rows.get(key, (None, 0))


@dataclass
class _Slot:
    value: Any = MISSING
    version: int = 0  # version of ``value`` (0 when unknown, as after a plain set)
    tombstone: int = 0  # newest version announced by ``invalidate``: older fills are stale


class CacheServer:
    """A memcached-like server with the three tools the fixes need.

    * plain ``get`` / ``set`` / ``delete``;
    * ``set_if_newer`` / ``invalidate``: versioned compare-and-set. An
      invalidation keeps a tombstone with the new version so a late fill of an
      older version is refused even though the value is gone. Tombstones must
      outlive the slowest read-to-set; a real server expires them after a few
      seconds (left out here to keep the example small).
    * ``lease_get`` / ``lease_set``: Facebook-style leases. A real server lets
      a lease expire (memcache at Facebook hands out a new token after 10
      seconds). That is left out here, so if the holder crashes or its database
      read fails, the key stays uncached until somebody deletes it.
    """

    def __init__(self) -> None:
        """Create an empty server."""
        self._slots: dict[Hashable, _Slot] = {}
        self._leases: dict[Hashable, int] = {}
        self._next_token = itertools.count(1)
        self.rejected_sets = 0

    # -- plain ---------------------------------------------------------------
    def get(self, key: Hashable) -> Any:
        """Value or :data:`MISSING`."""
        slot = self._slots.get(key)
        return MISSING if slot is None else slot.value

    def set(self, key: Hashable, value: Any) -> None:
        """Unconditional set (the cause of races 2 and 3)."""
        self._slots.setdefault(key, _Slot()).value = value

    def delete(self, key: Hashable) -> None:
        """Remove the value and invalidate any outstanding lease. Idempotent."""
        slot = self._slots.get(key)
        if slot is not None:
            slot.value = MISSING
        self._leases.pop(key, None)

    # -- versioned -------------------------------------------------------------
    def set_if_newer(self, key: Hashable, value: Any, version: int) -> bool:
        """Store ``value`` unless the cache already knows a newer version of ``key``.

        Refused when ``version`` is older than the tombstone left by the last
        invalidation, or older than the version of the value already cached.
        Equal versions are accepted (refilling the current row is harmless).
        """
        slot = self._slots.setdefault(key, _Slot())
        floor = max(slot.tombstone, slot.version if slot.value is not MISSING else 0)
        if version < floor:
            self.rejected_sets += 1
            return False
        slot.value, slot.version = value, version
        return True

    def invalidate(self, key: Hashable, version: int) -> None:
        """Drop the value and remember ``version`` as a tombstone.

        The tombstone keeps the maximum, so duplicate or reordered
        invalidation messages (for example from a change-data-capture stream)
        are harmless: an old invalidation can never lower it.
        """
        slot = self._slots.setdefault(key, _Slot())
        slot.tombstone = max(slot.tombstone, version)
        if slot.value is not MISSING and slot.version < slot.tombstone:
            slot.value = MISSING

    def version(self, key: Hashable) -> int:
        """Highest version the cache knows for ``key`` (cached value or tombstone)."""
        slot = self._slots.get(key)
        return 0 if slot is None else max(slot.version, slot.tombstone)

    # -- leases ----------------------------------------------------------------
    def lease_get(self, key: Hashable) -> tuple[Any, int | None]:
        """``(value, None)`` on a hit; on a miss ``(MISSING, token)`` for the first caller
        and ``(MISSING, None)`` for callers while that lease is outstanding."""
        value = self.get(key)
        if value is not MISSING:
            return value, None
        if key in self._leases:
            return MISSING, None
        token = next(self._next_token)
        self._leases[key] = token
        return MISSING, token

    def lease_set(self, key: Hashable, value: Any, token: int) -> bool:
        """Fill ``key`` only if ``token`` is still the live lease for it."""
        if self._leases.get(key) != token:
            self.rejected_sets += 1
            return False
        del self._leases[key]
        self.set(key, value)
        return True


# ---------------------------------------------------------------------------
# Strategies. Each read/write is a generator; every ``yield`` is a point where
# another actor may run. The yielded string labels the step just done.
# ---------------------------------------------------------------------------
class Strategy:
    """Base class: reads and writes against one database and one cache server."""

    name = "base"

    def __init__(self, db: VersionedDatabase, cache: CacheServer) -> None:
        self.db = db
        self.cache = cache

    def read(self, key: Hashable) -> Step:
        """Cache-aside read with an unconditional fill."""
        value = self.cache.get(key)
        if value is not MISSING:
            return value
        yield "miss"
        value, _ = self.db.read(key)
        yield f"read db {value}"
        self.cache.set(key, value)
        return value

    def write(self, key: Hashable, value: Any) -> Step:  # abstract
        raise NotImplementedError
        yield


class DeleteBeforeCommit(Strategy):
    """Race 1: invalidate first, then commit. A reader can refill the old row in between."""

    name = "delete_before_commit"

    def write(self, key, value):
        self.cache.delete(key)
        yield "delete"
        self.db.commit(key, value)
        return None


class DeleteAfterCommit(Strategy):
    """The textbook cache-aside write. Still open to race 2 (stale fill)."""

    name = "delete_after_commit"

    def write(self, key, value):
        self.db.commit(key, value)
        yield "commit"
        self.cache.delete(key)
        return None


class DoubleDelete(DeleteAfterCommit):
    """Delete after commit, wait, delete again. Shrinks race 2's window, does not close it."""

    name = "double_delete"

    def write(self, key, value):
        self.db.commit(key, value)
        yield "commit"
        self.cache.delete(key)
        yield "delete; wait"  # in production: a delayed job, e.g. 500 ms later
        self.cache.delete(key)
        return None


class VersionedSets(Strategy):
    """Fill with compare-and-set on the row version; invalidate leaves a version tombstone."""

    name = "versioned_sets"

    def read(self, key):
        value = self.cache.get(key)
        if value is not MISSING:
            return value
        yield "miss"
        value, version = self.db.read(key)
        yield f"read db {value} v{version}"
        self.cache.set_if_newer(key, value, version)
        return value

    def write(self, key, value):
        version = self.db.commit(key, value)
        yield f"commit v{version}"
        self.cache.invalidate(key, version)
        return None


class Leases(Strategy):
    """Memcache leases: only the token holder may fill, and a delete kills the token."""

    name = "leases"

    def read(self, key):
        value, token = self.cache.lease_get(key)
        if value is not MISSING:
            return value
        yield "miss (lease)" if token is not None else "miss (no lease)"
        value, _ = self.db.read(key)
        yield f"read db {value}"
        if token is not None:
            self.cache.lease_set(key, value, token)
        return value

    def write(self, key, value):
        self.db.commit(key, value)
        yield "commit"
        self.cache.delete(key)
        return None


class UpdateOnWrite(Strategy):
    """Race 3: writers set the new value in the cache instead of deleting it."""

    name = "update_on_write"

    def write(self, key, value):
        self.db.commit(key, value)
        yield "commit"
        self.cache.set(key, value)
        return None


class VersionedUpdateOnWrite(VersionedSets):
    """Update-on-write made safe: the cache keeps whichever version is newest."""

    name = "versioned_update_on_write"

    def write(self, key, value):
        version = self.db.commit(key, value)
        yield f"commit v{version}"
        self.cache.set_if_newer(key, value, version)
        return None


STRATEGIES: dict[str, type[Strategy]] = {
    cls.name: cls
    for cls in (DeleteBeforeCommit, DeleteAfterCommit, DoubleDelete, VersionedSets, Leases,
                UpdateOnWrite, VersionedUpdateOnWrite)
}


# ---------------------------------------------------------------------------
# Running interleavings
# ---------------------------------------------------------------------------
@dataclass
class Outcome:
    """Result of one interleaving."""

    schedule: list[str]
    trace: list[str] = field(default_factory=list)
    results: dict[str, Any] = field(default_factory=dict)
    cached: Any = MISSING
    committed: Any = None

    @property
    def stale(self) -> bool:
        """True when, after every actor finished, the cache holds a value the DB no longer has."""
        return self.cached is not MISSING and self.cached != self.committed


World = Callable[[], tuple[VersionedDatabase, CacheServer, dict[str, Step]]]


def run_schedule(world: World, schedule: list[str], key: Hashable = "k") -> Outcome:
    """Build a fresh world and step its actors in ``schedule`` order.

    Each entry names an actor; that actor runs until its next ``yield`` (or
    finishes). Actors still running when the schedule ends are finished in
    name order. Naming an actor that already finished is an error, so a
    typo in a test schedule fails loudly.
    """
    db, cache, actors = world()
    out = Outcome(schedule=list(schedule))
    alive = dict(actors)

    def step(name: str) -> None:
        try:
            label = next(alive[name])
            out.trace.append(f"{name}: {label}")
        except StopIteration as stop:
            out.results[name] = stop.value
            out.trace.append(f"{name}: done -> {stop.value}")
            del alive[name]

    for name in schedule:
        if name not in alive:
            raise ValueError(f"actor {name} already finished at this point of the schedule")
        step(name)
    for name in sorted(alive):
        while name in alive:
            step(name)
    out.cached = cache.get(key)
    out.committed = db.current(key)[0]
    return out


def explore(world: World, key: Hashable = "k") -> list[Outcome]:
    """Run every possible interleaving of the world's actors (depth-first, replaying prefixes)."""
    outcomes: list[Outcome] = []

    def alive_after(prefix: list[str]) -> list[str]:
        _, _, actors = world()
        alive = dict(actors)
        for name in prefix:
            try:
                next(alive[name])
            except StopIteration:
                del alive[name]
        return sorted(alive)

    def walk(prefix: list[str]) -> None:
        names = alive_after(prefix)
        if not names:
            # Re-run the full schedule to collect labels and the final state.
            outcomes.append(run_schedule(world, prefix, key))
            return
        for name in names:
            walk([*prefix, name])

    walk([])
    return outcomes


def reader_writer_world(strategy: type[Strategy], warm: bool) -> World:
    """One reader and one writer on key ``k`` (row starts as ``v1``); cache warm or cold."""

    def build():
        db = VersionedDatabase({"k": "v1"})
        cache = CacheServer()
        if warm:
            if strategy in (VersionedSets, VersionedUpdateOnWrite):
                cache.set_if_newer("k", "v1", 1)
            else:
                cache.set("k", "v1")
        s = strategy(db, cache)
        return db, cache, {"R": s.read("k"), "W": s.write("k", "v2")}

    return build


def two_writers_world(strategy: type[Strategy]) -> World:
    """Two writers (``v2`` and ``v3``) on a warm key, then nothing else."""

    def build():
        db = VersionedDatabase({"k": "v1"})
        cache = CacheServer()
        if strategy in (VersionedSets, VersionedUpdateOnWrite):
            cache.set_if_newer("k", "v1", 1)
        else:
            cache.set("k", "v1")
        s = strategy(db, cache)
        return db, cache, {"A": s.write("k", "v2"), "B": s.write("k", "v3")}

    return build


def race_table() -> dict[str, dict[str, int]]:
    """For each strategy: interleavings tried and how many end with a stale cache."""
    table: dict[str, dict[str, int]] = {}
    for name, strategy in STRATEGIES.items():
        row = {}
        for label, world in (("reader_writer_cold", reader_writer_world(strategy, warm=False)),
                             ("reader_writer_warm", reader_writer_world(strategy, warm=True)),
                             ("two_writers", two_writers_world(strategy))):
            outcomes = explore(world)
            row[f"{label}_interleavings"] = len(outcomes)
            row[f"{label}_stale"] = sum(o.stale for o in outcomes)
        table[name] = row
    return table
