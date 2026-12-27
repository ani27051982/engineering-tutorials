"""Scaling the delivery tier: partitions by user id, per-user ordering, consumer groups.

One in-memory queue and one worker (examples 1 to 5) stop being enough
somewhere around a few thousand deliveries per second. The production shape is
a partitioned log (Kafka, Pulsar, Kinesis, or SQS FIFO with message groups):

* **Partition key = recipient user id.** ``partition_for(user_id, P)`` hashes
  the id with a stable hash (BLAKE2b, never Python's per-process ``hash()``)
  and takes it modulo ``P``. Every message for one user lands in one
  partition, so one consumer sees them in order ("order shipped" before
  "order delivered"). Users spread evenly: with a million users over 64
  partitions the busiest partition holds about 3% more than the average.
* **Per-user ordering without head-of-line blocking.** :class:`KeyedQueue`
  is one partition. It keeps a FIFO per user and lets a user's next message
  run only after the previous one is acknowledged. A message waiting for a
  retry blocks *that user* only, not the other users of the partition (a
  plain partition FIFO would stall everyone behind one failing SMS).
* **Consumer groups and rebalancing.** :class:`ConsumerGroup` assigns
  partitions to workers. The sticky assignment keeps every partition whose
  owner survives and moves only what it must; a range assignment (Kafka's
  old default) recomputes everything and moves far more. Each assignment
  bumps a *generation*: a worker that was paused (a long GC, a network
  partition) and comes back with an old generation is a zombie, and
  :meth:`ConsumerGroup.check` fences it off so its late acknowledgements
  cannot overwrite the new owner's progress. A real worker has to call it
  before every send and every acknowledgement. The pipeline of this lesson
  assigns partitions once and never rebalances, so the fence is modelled and
  tested here on its own.

Hot keys: the partition key is the *recipient*, so a campaign to a million
users spreads perfectly. The skew comes from a few users who receive a lot
(a celebrity's "new follower" pushes, a bot hammering "forgot password" for
one phone number). Per-user rate limits (example 4) cap what one user can put
into a partition, and the keyed queue keeps one busy user from blocking the
others. Keying by *tenant* or *sender* instead would put a whole tenant's
campaign on one partition: :func:`skew_report` shows the difference.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import hashlib
import heapq
import itertools
import math
from collections import deque
from collections.abc import Iterable
from dataclasses import dataclass


def stable_hash(key: str) -> int:
    """64-bit BLAKE2b of ``key``: the same in every process and on every machine."""
    return int.from_bytes(hashlib.blake2b(key.encode(), digest_size=8).digest(), "big")


def partition_for(key: str, partitions: int) -> int:
    """The partition that owns ``key`` (``stable_hash % partitions``)."""
    if partitions < 1:
        raise ValueError("partitions must be positive")
    return stable_hash(key) % partitions


def skew_report(keys: Iterable[str], partitions: int) -> dict:
    """Messages per partition for a stream of keys: max, mean and max/mean (1.0 is perfect)."""
    counts = [0] * partitions
    for k in keys:
        counts[partition_for(k, partitions)] += 1
    total = sum(counts)
    mean = total / partitions
    return {
        "partitions": partitions,
        "messages": total,
        "max": max(counts),
        "min": min(counts),
        "mean": round(mean, 2),
        "max_over_mean": round(max(counts) / mean, 3) if mean else 0.0,
        "empty_partitions": counts.count(0),
    }


class KeyedQueue:
    """One partition: FIFO per key, and a key's next item waits while an earlier one is in flight.

    ``pop(now)`` returns the oldest eligible head among keys that are not in
    flight. The caller must then ``ack`` (done: the key's next item becomes
    eligible), ``retry`` (the same item comes back at ``ready_at``, still
    ahead of the key's later items) or ``release`` (it could not even be
    attempted, for example no provider had a free slot).

    ``ordered=False`` turns the per-key blocking off (every item is its own
    key), which is what a plain pool of competing consumers does; the tests
    use it to show the reordering it allows.
    """

    def __init__(self, ordered: bool = True) -> None:
        """Start empty."""
        self.ordered = ordered
        self._seq = itertools.count()
        self._per_key: dict[str, deque[list]] = {}  # key -> deque of [ready_at, item]
        self._heap: list[tuple[float, int, str]] = []  # eligible heads only
        self._inflight: set[str] = set()
        self._size = 0

    def push(self, key: str, item, ready_at: float) -> None:
        """Append ``item`` to ``key``'s FIFO; it may run at ``ready_at`` once earlier items are done."""
        seq = next(self._seq)
        if not self.ordered:
            key = f"{key}#{seq}"
        dq = self._per_key.get(key)
        if dq is None:
            dq = self._per_key[key] = deque()
        dq.append([ready_at, item])
        self._size += 1
        if len(dq) == 1 and key not in self._inflight:
            heapq.heappush(self._heap, (ready_at, seq, key))

    def pop(self, now: float):
        """``(key, item)`` of the oldest eligible head with ``ready_at <= now``, or None."""
        if not self._heap or self._heap[0][0] > now:
            return None
        _, _, key = heapq.heappop(self._heap)
        self._inflight.add(key)
        return key, self._per_key[key][0][1]

    def ack(self, key: str) -> None:
        """The in-flight head of ``key`` is done; the next item of ``key`` becomes eligible."""
        self._inflight.discard(key)
        dq = self._per_key[key]
        dq.popleft()
        self._size -= 1
        if dq:
            heapq.heappush(self._heap, (dq[0][0], next(self._seq), key))
        else:
            del self._per_key[key]

    def retry(self, key: str, ready_at: float) -> None:
        """Put the in-flight head of ``key`` back, eligible again at ``ready_at``."""
        self._inflight.discard(key)
        head = self._per_key[key][0]
        head[0] = ready_at
        heapq.heappush(self._heap, (ready_at, next(self._seq), key))

    def release(self, key: str) -> None:
        """Put the in-flight head back unchanged (it was never attempted)."""
        self.retry(key, self._per_key[key][0][0])

    def next_ready_at(self) -> float | None:
        """Earliest time an eligible head can run, or None if nothing is eligible."""
        return self._heap[0][0] if self._heap else None

    def blocked_keys(self) -> int:
        """Keys with an item in flight (their later items wait)."""
        return len(self._inflight)

    def __len__(self) -> int:
        return self._size


class StaleGeneration(Exception):
    """A worker acted on a partition with an old generation (a zombie after a rebalance)."""


@dataclass(frozen=True)
class Lease:
    """What a worker holds for one partition: the generation it was granted in."""

    partition: int
    worker: str
    generation: int


class ConsumerGroup:
    """Partitions shared by a group of workers, with sticky rebalancing and generation fencing."""

    def __init__(self, partitions: int) -> None:
        """``partitions`` fixed partitions, no workers yet."""
        if partitions < 1:
            raise ValueError("partitions must be positive")
        self.partitions = partitions
        self.generation = 0
        self._owner: dict[int, str] = {}

    @staticmethod
    def range_assignment(partitions: int, workers: list[str]) -> dict[int, str]:
        """Contiguous ranges per sorted worker (Kafka's RangeAssignor): simple, moves a lot."""
        ws = sorted(workers)
        per, extra = divmod(partitions, len(ws))
        out, p = {}, 0
        for i, w in enumerate(ws):
            for _ in range(per + (1 if i < extra else 0)):
                out[p] = w
                p += 1
        return out

    def sticky_assignment(self, workers: list[str]) -> dict[int, str]:
        """Keep each partition with its owner if that owner survives and is not over quota."""
        ws = sorted(set(workers))
        if not ws:
            raise ValueError("a group needs at least one worker")
        base, extra = divmod(self.partitions, len(ws))
        # The workers that already own the most keep the larger quotas, so fewer partitions move.
        owned = {w: sorted(p for p, o in self._owner.items() if o == w) for w in ws}
        by_load = sorted(ws, key=lambda w: (-len(owned[w]), w))
        quota = {w: base + (1 if i < extra else 0) for i, w in enumerate(by_load)}
        out: dict[int, str] = {}
        free: list[int] = []
        for p in range(self.partitions):
            owner = self._owner.get(p)
            if owner in quota and quota[owner] > 0:
                out[p] = owner
                quota[owner] -= 1
            else:
                free.append(p)
        for p in free:
            w = max(by_load, key=lambda x: (quota[x], -by_load.index(x)))
            out[p] = w
            quota[w] -= 1
        return out

    def rebalance(self, workers: list[str], strategy: str = "sticky") -> dict:
        """Reassign every partition to ``workers``; bump the generation; report what moved."""
        if strategy == "sticky":
            new = self.sticky_assignment(workers)
        elif strategy == "range":
            new = self.range_assignment(self.partitions, workers)
        else:
            raise ValueError(f"unknown strategy {strategy!r}")
        moved = sum(1 for p, w in new.items() if p in self._owner and self._owner[p] != w)
        self._owner = new
        self.generation += 1
        loads = [sum(1 for w in new.values() if w == x) for x in sorted(set(workers))]
        return {"generation": self.generation, "moved": moved, "max_load": max(loads), "min_load": min(loads)}

    def lease(self, partition: int) -> Lease:
        """The current owner of ``partition`` and the generation it was granted in."""
        return Lease(partition, self._owner[partition], self.generation)

    def partitions_of(self, worker: str) -> list[int]:
        """Partitions currently owned by ``worker``."""
        return sorted(p for p, w in self._owner.items() if w == worker)

    def check(self, lease: Lease) -> None:
        """Raise :class:`StaleGeneration` unless ``lease`` is still current (fencing)."""
        if lease.generation != self.generation or self._owner.get(lease.partition) != lease.worker:
            raise StaleGeneration(
                f"{lease.worker} holds partition {lease.partition} from generation {lease.generation}; "
                f"current generation is {self.generation}, owner {self._owner.get(lease.partition)}")


def partitions_needed(peak_per_s: float, per_partition_per_s: float, headroom: float = 2.0) -> int:
    """Partitions for a peak rate, with headroom, rounded up to a power of two (cheap to split later)."""
    raw = peak_per_s * headroom / per_partition_per_s
    return 1 << max(0, math.ceil(math.log2(max(raw, 1))))
