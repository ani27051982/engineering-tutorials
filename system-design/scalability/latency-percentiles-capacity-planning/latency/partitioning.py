"""Partitioning: routing series (or tenants) to shards, and moving the heavy ones off a hot shard.

Two uses in this lesson:

* the latency service itself splits its series over shards (each with its
  own lock and memory) with :class:`ShardMap`: a stable BLAKE2b hash of the
  series name, plus explicit overrides for series that were moved;
* the partitioning example models a sharded backend where each shard is an
  M/M/c queue. Load per tenant is skewed (Zipf), so hashing leaves one shard
  busier than the rest; queueing turns that extra utilisation into a much
  longer tail, and the hottest shard ends up owning most of the global p99.
  :func:`plan_rebalance` moves the heaviest movable tenants from the hottest
  shard to the coolest until every shard is under a target utilisation or
  nothing more fits, and
  reports tenants that are too big for any shard (those need splitting, see
  the hot-keys lesson, not moving).

Python's built-in ``hash()`` of a string changes from process to process, so
two servers would disagree on where a series lives; the hash here is pinned.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import hashlib
import threading
from collections.abc import Callable


def stable_hash(key: str) -> int:
    """64-bit BLAKE2b of the key (the same in every process and on every machine)."""
    return int.from_bytes(hashlib.blake2b(key.encode(), digest_size=8).digest(), "big")


class ShardMap:
    """Key to shard: hash modulo the shard count, unless the key was moved explicitly."""

    def __init__(self, shards: int) -> None:
        """``shards`` shards numbered 0 to shards - 1."""
        if shards < 1:
            raise ValueError("at least one shard")
        self.shards = shards
        self.overrides: dict[str, int] = {}
        self.version = 0
        self._lock = threading.Lock()

    def home(self, key: str) -> int:
        """Where the hash puts the key."""
        return stable_hash(key) % self.shards

    def owner(self, key: str) -> int:
        """Where the key lives now."""
        with self._lock:
            return self.overrides.get(key, self.home(key))

    def move(self, key: str, to: int) -> None:
        """Pin ``key`` to shard ``to`` (the caller moves its data)."""
        if not 0 <= to < self.shards:
            raise ValueError("no such shard")
        with self._lock:
            if to == self.home(key):
                self.overrides.pop(key, None)
            else:
                self.overrides[key] = to
            self.version += 1


def shard_loads(loads: dict[str, float], owner: Callable[[str], int], shards: int) -> list[float]:
    """Total load per shard."""
    out = [0.0] * shards
    for key, load in loads.items():
        out[owner(key)] += load
    return out


def plan_rebalance(loads: dict[str, float], owner: Callable[[str], int], shards: int, capacity: float,
                   target: float = 0.7, max_moves: int = 100) -> dict:
    """Greedy moves from the hottest shard to the coolest until every shard is at or below ``target``, or nothing fits.

    Each step takes the hottest shard and moves its *largest* key that still
    fits on the coolest shard under the target, which usually needs few
    moves. If nothing fits, it moves the largest key that still lowers the
    hotter of the two. Greedy means: not always the fewest moves, and it can
    end with a shard above the target although some cleverer plan exists. A
    key whose own load is above ``target x capacity`` can never fit anywhere:
    it is reported in ``too_big_to_move`` and needs splitting. A shard that
    nothing can leave is skipped, so the other hot shards are still relieved.
    Returns the moves and the per-shard utilisation before and after.
    """
    where = {k: owner(k) for k in loads}
    per = shard_loads(loads, lambda k: where[k], shards)
    before = [p / capacity for p in per]
    limit = target * capacity
    too_big = sorted(k for k, v in loads.items() if v > limit)
    moves = []
    stuck: set[int] = set()  # hot shards with no key that can go (the coolest shard only fills up, so they stay stuck)
    while len(moves) < max_moves and len(stuck) < shards:
        hot = max((s for s in range(shards) if s not in stuck), key=lambda s: (per[s], -s))
        cool = min(range(shards), key=lambda s: (per[s], s))
        if per[hot] <= limit or hot == cool:
            break
        keys = sorted((k for k in loads if where[k] == hot and k not in too_big), key=lambda k: (-loads[k], k))
        pick = next((k for k in keys if per[cool] + loads[k] <= limit), None)
        if pick is None:
            pick = next((k for k in keys if max(per[hot] - loads[k], per[cool] + loads[k]) < per[hot]), None)
        if pick is None:
            stuck.add(hot)
            continue
        per[hot] -= loads[pick]
        per[cool] += loads[pick]
        where[pick] = cool
        moves.append({"key": pick, "load": loads[pick], "from": hot, "to": cool})
    moved_load = sum(m["load"] for m in moves)
    return {
        "moves": moves,
        "moved_share_of_load": moved_load / sum(loads.values()) if loads else 0.0,
        "moved_share_of_keys": len(moves) / len(loads) if loads else 0.0,
        "utilisation_before": before,
        "utilisation_after": [p / capacity for p in per],
        "too_big_to_move": too_big,
        "placement": where,
    }
