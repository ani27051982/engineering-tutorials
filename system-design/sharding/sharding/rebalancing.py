"""Example 5: rebalancing (resharding) and measuring key movement.

When shards are added or removed, data must move to the new owners. Two
questions matter:

1. **How much moves?** :func:`movement_report` compares two routers over a
   set of keys. ``hash % N`` moves about N/(N+1) of keys when a shard is
   added; a consistent-hash ring moves about 1/(N+1).
2. **How do we move it without downtime?** :class:`Rebalancer` drives an
   online migration in small batches. Between batches the store keeps serving
   reads and writes (dual read, write to new owner; see
   :mod:`sharding.store`). Batches keep each step short, which in a real
   system bounds the load added to the shards and lets the job pause.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections import Counter
from collections.abc import Iterable
from dataclasses import dataclass, field

from sharding.router import ShardRouter
from sharding.store import ShardedKeyValueStore


@dataclass(frozen=True)
class Move:
    """One key that has to go from ``source`` to ``target``."""

    key: object
    source: str
    target: str


@dataclass
class MovementReport:
    """How many keys change owner between two routers."""

    total: int
    moved: int
    before: dict[str, int] = field(default_factory=dict)
    after: dict[str, int] = field(default_factory=dict)

    @property
    def percent_moved(self) -> float:
        """Share of keys that move, in percent (0.0 for no keys)."""
        return 100.0 * self.moved / self.total if self.total else 0.0

    def as_dict(self) -> dict[str, object]:
        """JSON-friendly form, used by the golden files and the report test."""
        return {
            "total": self.total,
            "moved": self.moved,
            "percent_moved": round(self.percent_moved, 2),
            "before": dict(sorted(self.before.items())),
            "after": dict(sorted(self.after.items())),
        }


def plan_moves(keys: Iterable[object], old: ShardRouter, new: ShardRouter) -> list[Move]:
    """Every key whose owner differs between ``old`` and ``new``, in input order."""
    plan = []
    for key in keys:
        source, target = old.shard_for(key), new.shard_for(key)
        if source != target:
            plan.append(Move(key, source, target))
    return plan


def movement_report(keys: Iterable[object], old: ShardRouter, new: ShardRouter) -> MovementReport:
    """Count keys per shard before and after, and how many change owner."""
    keys = list(keys)
    before = Counter(old.shard_for(k) for k in keys)
    after = Counter(new.shard_for(k) for k in keys)
    moved = sum(1 for k in keys if old.shard_for(k) != new.shard_for(k))
    return MovementReport(len(keys), moved, dict(before), dict(after))


class Rebalancer:
    """Online migration of a :class:`ShardedKeyValueStore` to a new router.

    Usage::

        rebalancer = Rebalancer(store, new_router, batch_size=100)
        while not rebalancer.done:
            rebalancer.step()       # the store keeps serving between steps
        rebalancer.finish()
    """

    def __init__(self, store: ShardedKeyValueStore, new_router: ShardRouter, batch_size: int = 100) -> None:
        """Switch the store into migration mode and plan the moves."""
        if batch_size <= 0:
            raise ValueError("batch_size must be positive")
        self.store = store
        self.batch_size = batch_size
        # Switch first, then plan. From the switch on, every write goes to the
        # new owner, so the snapshot holds every key that may still be on its
        # old one. The other way round, a key written between the two steps
        # would be on its old owner and in no plan: unreachable after finish().
        old_router = store.router
        store.begin_migration(new_router)
        self.plan = plan_moves(sorted(store.keys(), key=repr), old_router, new_router)
        self._cursor = 0
        self.moved = 0
        self.skipped = 0

    @property
    def done(self) -> bool:
        """True once every planned move has been attempted."""
        return self._cursor >= len(self.plan)

    @property
    def progress(self) -> float:
        """Fraction of the plan processed, from 0.0 to 1.0."""
        return self._cursor / len(self.plan) if self.plan else 1.0

    def step(self) -> int:
        """Move the next batch. Returns how many keys actually moved."""
        batch = self.plan[self._cursor : self._cursor + self.batch_size]
        self._cursor += len(batch)
        moved_now = 0
        for move in batch:
            if self.store.move_key(move.key, move.source, move.target):
                moved_now += 1
            else:
                self.skipped += 1  # rewritten or deleted since the plan was made
        self.moved += moved_now
        return moved_now

    def finish(self) -> None:
        """Run any remaining batches and make the new router authoritative."""
        while not self.done:
            self.step()
        self.store.complete_migration()
