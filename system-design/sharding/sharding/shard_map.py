"""Example 6: a versioned shard map, and a service that hands it out.

Keys are hashed into a fixed number of **slots** (logical shards, 4,096 here;
Redis Cluster uses 16,384, Vitess uses a 64-bit keyspace id). The shard map
assigns contiguous slot ranges to physical shards. Moving data then means
moving slot ranges, and the map is small enough (a few hundred ranges) that
every router can cache all of it.

Every change produces a new map with ``version + 1``. That version is the
heart of safe resharding:

* routers cache the map and send its version with each request;
* a shard checks that it owns the key's slot; if not it answers
  :class:`~sharding.node.WrongShard` (Redis says ``MOVED``, MongoDB says
  ``StaleConfig``) and the router refreshes its map and retries;
* :meth:`ShardMapService.publish` is a compare-and-set on the version, so two
  operators (or two resharding jobs) can never both install "version 8";
* :meth:`ShardMapService.begin_move` lets one job at a time claim a slot, so two
  jobs never copy the same data.

Hash tags: a key like ``"{acme}:order-7"`` is hashed only on ``acme`` (the text
between the first ``{`` and the next ``}``), the same rule as Redis Cluster.
All of a tenant's keys then share one slot and one shard, so a transaction
over them is local. The flip side: a huge tenant is one hot slot that no
split can divide (see :mod:`sharding.skew`).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import bisect
import threading
from dataclasses import dataclass, field

from sharding.hashing import stable_hash

#: Number of slots (logical shards). Fixed for the life of the cluster.
NUM_SLOTS = 4096


def hash_tag(key: object) -> object:
    """The part of ``key`` that is hashed: the ``{tag}`` if present, else the key."""
    if isinstance(key, str):
        start = key.find("{")
        if start != -1:
            end = key.find("}", start + 1)
            if end > start + 1:  # "{}" (empty tag) hashes the whole key, like Redis
                return key[start + 1 : end]
    return key


def slot_of(key: object, num_slots: int = NUM_SLOTS) -> int:
    """Slot of ``key`` in ``[0, num_slots)``."""
    return stable_hash(hash_tag(key)) % num_slots


@dataclass(frozen=True)
class ShardMap:
    """An immutable, versioned assignment of slot ranges to shards.

    ``starts[i]`` is the first slot of range ``i`` and ``owners[i]`` its shard;
    range ``i`` ends where range ``i + 1`` starts (the last one at ``num_slots``).
    """

    version: int
    starts: tuple[int, ...]
    owners: tuple[str, ...]
    num_slots: int = NUM_SLOTS

    def __post_init__(self) -> None:
        if not self.starts or self.starts[0] != 0:
            raise ValueError("the first range must start at slot 0")
        if len(self.starts) != len(self.owners):
            raise ValueError("one owner per range")
        if any(a >= b for a, b in zip(self.starts, self.starts[1:])) or self.starts[-1] >= self.num_slots:
            raise ValueError("range starts must be increasing and inside the slot space")

    @classmethod
    def even(cls, shards: list[str], num_slots: int = NUM_SLOTS, version: int = 1) -> ShardMap:
        """Split the slots into ``len(shards)`` equal contiguous ranges."""
        if not shards or len(set(shards)) != len(shards):
            raise ValueError("need unique shard names")
        starts = tuple(i * num_slots // len(shards) for i in range(len(shards)))
        return cls(version, starts, tuple(shards), num_slots)

    # -- routing (the ShardRouter protocol) ---------------------------------

    def shard_for_slot(self, slot: int) -> str:
        """Owner of one slot."""
        return self.owners[bisect.bisect_right(self.starts, slot) - 1]

    def shard_for(self, key: object) -> str:
        """Owner of ``key``."""
        return self.shard_for_slot(slot_of(key, self.num_slots))

    @property
    def shard_names(self) -> list[str]:
        """Every shard that owns at least one range, sorted."""
        return sorted(set(self.owners))

    # -- inspection -----------------------------------------------------------

    def ranges(self) -> list[tuple[int, int, str]]:
        """``(first_slot, end_slot_exclusive, shard)`` for every range."""
        ends = [*self.starts[1:], self.num_slots]
        return [(lo, hi, s) for lo, hi, s in zip(self.starts, ends, self.owners)]

    def ranges_of(self, shard: str) -> list[tuple[int, int]]:
        """The slot ranges ``shard`` owns."""
        return [(lo, hi) for lo, hi, s in self.ranges() if s == shard]

    def slots_owned(self) -> dict[str, int]:
        """Number of slots per shard (a rough "share of the data")."""
        out: dict[str, int] = {}
        for lo, hi, s in self.ranges():
            out[s] = out.get(s, 0) + hi - lo
        return dict(sorted(out.items()))

    # -- changes (each returns a new map, version + 1) --------------------------

    def with_move(self, lo: int, hi: int, target: str) -> ShardMap:
        """A new map where slots ``[lo, hi)`` belong to ``target``."""
        if not 0 <= lo < hi <= self.num_slots:
            raise ValueError("bad slot range")
        owner = [self.shard_for_slot(s) for s in range(self.num_slots)] if self.num_slots <= 65536 else None
        if owner is None:  # not used with the default slot count
            raise ValueError("slot space too large for this simple implementation")
        owner[lo:hi] = [target] * (hi - lo)
        starts, owners = [0], [owner[0]]
        for slot in range(1, self.num_slots):
            if owner[slot] != owners[-1]:
                starts.append(slot)
                owners.append(owner[slot])
        return ShardMap(self.version + 1, tuple(starts), tuple(owners), self.num_slots)

    def as_dict(self) -> dict[str, object]:
        """JSON form served by ``GET /map``."""
        return {
            "version": self.version,
            "num_slots": self.num_slots,
            "ranges": [{"first_slot": lo, "end_slot": hi, "shard": s} for lo, hi, s in self.ranges()],
        }


class StaleMapVersion(Exception):
    """A publish raced with another one: the expected version is no longer current."""


class SlotsBusy(Exception):
    """Another resharding job has claimed some of these slots."""


@dataclass
class ShardMapService:
    """The source of truth for the shard map (ZooKeeper, etcd or a config DB in production).

    It keeps every published version so an operator can see the history and a
    rollback can republish an older layout as a *new* version.
    """

    current: ShardMap
    history: list[ShardMap] = field(default_factory=list)
    moves: list[tuple[int, int, str]] = field(default_factory=list)  # (lo, hi, job id) of unfinished moves
    fetches: int = 0

    def __post_init__(self) -> None:
        self._lock = threading.Lock()
        self._listeners: list = []
        if not self.history:
            self.history.append(self.current)

    def get(self) -> ShardMap:
        """The current map (a router calls this on start and after ``WrongShard``)."""
        with self._lock:
            self.fetches += 1
            return self.current

    def publish(self, new_map: ShardMap, expected_version: int) -> ShardMap:
        """Install ``new_map`` if the current version is still ``expected_version``.

        This compare-and-set is what keeps two concurrent resharding jobs from
        both believing they installed the next layout. Shards are told one
        after another, outside the lock, so for a moment they hold different
        versions (see :meth:`ShardNode.hand_over`).
        """
        with self._lock:
            if self.current.version != expected_version:
                raise StaleMapVersion(f"expected v{expected_version}, current is v{self.current.version}")
            if new_map.version != expected_version + 1:
                raise ValueError("a new map must have version current + 1")
            self.current = new_map
            self.history.append(new_map)
            listeners = list(self._listeners)
        for listener in listeners:
            listener(new_map)
        return new_map

    def begin_move(self, lo: int, hi: int, job_id: str) -> None:
        """Claim slots ``[lo, hi)`` for one job, or raise :class:`SlotsBusy` if the claim overlaps another.

        The version check in :meth:`publish` cannot see such a conflict: two
        jobs that copy the same slots may well publish one after the other. The
        claim outlives a crashed job, which has to be resumed or rolled back.
        """
        with self._lock:
            for a, b, other in self.moves:
                if a < hi and lo < b:
                    raise SlotsBusy(f"slots [{max(a, lo)}, {min(b, hi)}) are in the unfinished move {other}")
            self.moves.append((lo, hi, job_id))

    def end_move(self, lo: int, hi: int, job_id: str) -> None:
        """Release the claim: the move is done or rolled back, copies cleaned up."""
        with self._lock:
            self.moves.remove((lo, hi, job_id))

    def subscribe(self, listener) -> None:
        """Call ``listener(new_map)`` after every publish (shards use it to learn ownership)."""
        with self._lock:
            self._listeners.append(listener)
