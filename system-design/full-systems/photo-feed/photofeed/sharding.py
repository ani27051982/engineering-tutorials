"""Partitioning: users, posts and feeds live in logical shards mapped onto database nodes.

* **Keys.** Everything keyed by a user lives in that user's logical shard:
  the user row, their posts (the post id carries the shard, see
  :mod:`photofeed.ids`), their following list, their block list and their
  feed cache entry (a feed is keyed by the *viewer*). A user's logical shard
  is chosen once, from a stable hash of the username, and then read from the
  id forever.
* **Logical shards, then nodes.** There are many more logical shards (256
  here, thousands in production) than nodes. A node holds a set of logical
  shards; adding a node moves whole logical shards, so about 1/(n+1) of the
  data moves and no key is rehashed. With ``hash(key) % nodes`` almost every
  key would move (:func:`hash_mod_n_moved_fraction`).
* **Skew.** Rebalancing by weight (rows or requests per logical shard) moves
  the hottest shards that still fit to the coolest node. A logical shard
  heavier than a node's fair share (a celebrity's follower list, a viral
  post's likes) cannot be fixed by moving it: it is reported as too big and
  needs splitting (follower lists in buckets, sharded counters).
* **Stable hash.** BLAKE2b, never Python's ``hash()``, which is salted per
  process (a restart would put every user on another shard).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import hashlib
from collections.abc import Iterable


def stable_hash(key: str) -> int:
    """64-bit BLAKE2b of ``key`` (the same in every process and on every machine)."""
    return int.from_bytes(hashlib.blake2b(key.encode(), digest_size=8).digest(), "big")


class ShardMap:
    """Logical shard -> node assignment, with load-aware rebalancing."""

    def __init__(self, logical: int = 256, nodes: Iterable[str] = ("db-0", "db-1", "db-2", "db-3")) -> None:
        """Assign logical shard ``i`` to node ``i % len(nodes)``."""
        self.logical = logical
        self.nodes = list(nodes)
        if not self.nodes or logical < len(self.nodes):
            raise ValueError("need at least one node and at least one logical shard per node")
        self._owner = {i: self.nodes[i % len(self.nodes)] for i in range(logical)}
        # bumped on every move; in production clients cache the map and refresh on a stale version (not modelled)
        self.version = 1

    def logical_for(self, key: str) -> int:
        """The logical shard of a new key (a username when the user is created)."""
        return stable_hash(key) % self.logical

    def node_of(self, logical: int) -> str:
        """The node that holds ``logical`` now."""
        return self._owner[logical]

    def shards_on(self, node: str) -> list[int]:
        """Logical shards held by ``node``."""
        return sorted(i for i, n in self._owner.items() if n == node)

    def loads(self, weights: dict[int, float]) -> dict[str, float]:
        """Total weight per node (weights are per logical shard; missing means 0)."""
        out = {n: 0.0 for n in self.nodes}
        for i, n in self._owner.items():
            out[n] += weights.get(i, 0.0)
        return out

    def move(self, logical: int, node: str) -> None:
        """Reassign one logical shard and bump the version (in production: after its rows were copied)."""
        if node not in self.nodes:
            raise ValueError(f"unknown node {node}")
        self._owner[logical] = node
        self.version += 1

    def add_node(self, node: str, weights: dict[int, float] | None = None, tolerance: float = 0.05) -> dict:
        """Add an empty node and rebalance onto it; returns the plan that was applied."""
        if node in self.nodes:
            raise ValueError(f"{node} already exists")
        self.nodes.append(node)
        return self.rebalance(weights or {i: 1.0 for i in range(self.logical)}, tolerance)

    def rebalance(self, weights: dict[int, float], tolerance: float = 0.05) -> dict:
        """Move logical shards from the hottest to the coolest node until all are within tolerance.

        Greedy: take the hottest node, move its heaviest logical shard that
        keeps the coolest node at or under the mean x (1 + tolerance). When
        nothing fits it stops; a shard heavier than that limit on its own is
        reported in ``too_big`` (no node could hold it) and stays where it is.
        """
        before = self.loads(weights)
        mean = sum(before.values()) / len(self.nodes)
        limit = mean * (1 + tolerance)
        moves: list[dict] = []
        too_big: set[int] = set()
        loads = dict(before)
        for _ in range(self.logical * 2):
            hot = max(sorted(loads), key=lambda n: loads[n])
            cool = min(sorted(loads), key=lambda n: loads[n])
            if loads[hot] <= limit or hot == cool:
                break
            candidates = sorted((i for i in self.shards_on(hot) if i not in too_big),
                                key=lambda i: (-weights.get(i, 0.0), i))
            pick = next((i for i in candidates if weights.get(i, 0.0) > 0 and loads[cool] + weights[i] <= limit),
                        None)
            if pick is None:  # nothing on the hot node fits: report shards no node could ever hold, stop
                too_big.update(i for i in candidates if weights.get(i, 0.0) > limit)
                break
            self.move(pick, cool)
            loads[hot] -= weights[pick]
            loads[cool] += weights[pick]
            moves.append({"logical": pick, "from": hot, "to": cool, "weight": weights[pick]})
        total = sum(weights.values()) or 1.0
        return {
            "moves": moves,
            "moved_shards": len(moves),
            "moved_weight_fraction": sum(m["weight"] for m in moves) / total,
            "too_big": sorted(too_big),
            "load_before": before,
            "load_after": self.loads(weights),
            "max_over_mean_before": max(before.values()) / mean if mean else 0.0,
            "max_over_mean_after": max(self.loads(weights).values()) / mean if mean else 0.0,
        }


def hash_mod_n_moved_fraction(keys: Iterable[str], n_before: int, n_after: int) -> float:
    """Share of keys whose node changes when ``hash % n`` goes from ``n_before`` to ``n_after``."""
    keys = list(keys)
    moved = sum(1 for k in keys if stable_hash(k) % n_before != stable_hash(k) % n_after)
    return moved / len(keys) if keys else 0.0
