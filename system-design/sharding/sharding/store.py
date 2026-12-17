"""ShardedKeyValueStore: routes get/put/delete to shards through any router.

The store is the "application" side of sharding: it owns the shards (here
plain dicts with counters; in real life, database servers) and asks a
:class:`~sharding.router.ShardRouter` where each key lives.

While a migration is running (:mod:`sharding.rebalancing`), the store knows
two routers, the old and the new one, and follows these rules so that no
read misses data and no write is lost:

* read: try the new owner, fall back to the old owner (dual read);
* write: go to the new owner, and remove any copy left on the old owner, so a
  migration step can never later overwrite it with a stale value;
* delete: remove from both.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import threading
from collections.abc import Iterator
from dataclasses import dataclass, field
from typing import Any

from sharding.router import ShardRouter

_MISSING = object()


@dataclass
class Shard:
    """One shard: a named dict plus counters, standing in for a database server."""

    name: str
    data: dict[Any, Any] = field(default_factory=dict)
    reads: int = 0
    writes: int = 0

    def __len__(self) -> int:
        return len(self.data)


class ShardedKeyValueStore:
    """A key-value store spread over shards chosen by a pluggable router."""

    def __init__(self, router: ShardRouter) -> None:
        """Create a store with one empty shard per name the router knows."""
        self.router = router
        self.shards: dict[str, Shard] = {}
        self._next_router: ShardRouter | None = None
        self._lock = threading.RLock()
        self._ensure_shards(router)

    def _ensure_shards(self, router: ShardRouter) -> None:
        for name in router.shard_names:
            self.shards.setdefault(name, Shard(name))

    # -- routing helpers -------------------------------------------------

    def owner(self, key: object) -> str:
        """The shard a key should live on now (the new router during a migration)."""
        with self._lock:
            return (self._next_router or self.router).shard_for(key)

    @property
    def migrating(self) -> bool:
        """True between :meth:`begin_migration` and :meth:`complete_migration`."""
        return self._next_router is not None

    # -- data operations -------------------------------------------------

    def put(self, key: object, value: Any) -> str:
        """Store ``value`` under ``key``. Returns the shard that took the write."""
        with self._lock:
            target = self.owner(key)
            shard = self.shards[target]
            shard.data[key] = value
            shard.writes += 1
            if self._next_router is not None:
                old = self.router.shard_for(key)
                if old != target:
                    # Without this, a not-yet-migrated stale copy on the old
                    # shard would later be copied over this fresh write.
                    self.shards[old].data.pop(key, None)
            return target

    def get(self, key: object, default: Any = None) -> Any:
        """Return the value for ``key`` or ``default``."""
        with self._lock:
            shard = self.shards[self.owner(key)]
            shard.reads += 1
            value = shard.data.get(key, _MISSING)
            if value is _MISSING and self._next_router is not None:
                old = self.shards[self.router.shard_for(key)]
                if old is not shard:
                    old.reads += 1
                    value = old.data.get(key, _MISSING)
            return default if value is _MISSING else value

    def delete(self, key: object) -> bool:
        """Remove ``key`` everywhere it may live. Returns True if it existed."""
        with self._lock:
            found = self.shards[self.owner(key)].data.pop(key, _MISSING) is not _MISSING
            if self._next_router is not None:
                old = self.shards[self.router.shard_for(key)]
                found = (old.data.pop(key, _MISSING) is not _MISSING) or found
            return found

    def keys(self) -> Iterator[object]:
        """Every key on every shard (a scatter-gather over all shards)."""
        with self._lock:
            snapshot = [k for s in self.shards.values() for k in s.data]
        return iter(snapshot)

    def __len__(self) -> int:
        with self._lock:
            return sum(len(s) for s in self.shards.values())

    def distribution(self) -> dict[str, int]:
        """Number of keys per shard, sorted by shard name."""
        with self._lock:
            return {name: len(self.shards[name]) for name in sorted(self.shards)}

    # -- migration hooks (driven by sharding.rebalancing.Rebalancer) ------

    def begin_migration(self, new_router: ShardRouter) -> None:
        """Start routing new writes with ``new_router`` while old data still moves."""
        with self._lock:
            if self._next_router is not None:
                raise RuntimeError("a migration is already running")
            self._ensure_shards(new_router)
            self._next_router = new_router

    def move_key(self, key: object, source: str, target: str) -> bool:
        """Move one key from ``source`` to ``target`` if it is still on ``source``.

        Returns False when there was nothing to move (the key was rewritten or
        deleted after the plan was made, so the plan is stale for it).
        """
        with self._lock:
            value = self.shards[source].data.pop(key, _MISSING)
            if value is _MISSING:
                return False
            # A fresh write may already sit on the target; it wins.
            self.shards[target].data.setdefault(key, value)
            self.shards[target].writes += 1
            return True

    def complete_migration(self) -> None:
        """Make the new router the only router."""
        with self._lock:
            if self._next_router is None:
                raise RuntimeError("no migration is running")
            self.router, self._next_router = self._next_router, None
