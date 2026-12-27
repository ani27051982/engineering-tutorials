"""Example 3: consistent hashing with virtual nodes.

Hash both nodes and keys onto the same ring ``[0, 2**64)``. A key belongs to
the first node clockwise from its position. Adding a node only takes over the
keys between it and its predecessor, so about 1/(N+1) of the keys move,
instead of about N/(N+1) with ``hash % N``. Used by Dynamo, Cassandra, Riak,
memcached clients (ketama) and many load balancers.

With one point per node, the arcs between nodes have very different lengths
and load is badly skewed. Each physical node is therefore placed at many
points ("virtual nodes", default 100). More virtual nodes mean a smoother
spread and smaller, more numerous chunks moved on membership changes, at the
cost of a bigger ring to search (O(log(N * vnodes)) per lookup).

A ``weight`` per node gives a bigger machine proportionally more points.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import bisect

from sharding.hashing import stable_hash


class ConsistentHashRing:
    """A hash ring of named nodes, each with ``vnodes * weight`` points."""

    def __init__(self, nodes: list[str] | tuple[str, ...] = (), vnodes: int = 100) -> None:
        """Create a ring with ``nodes`` (weight 1 each) and ``vnodes`` points per unit weight."""
        if vnodes <= 0:
            raise ValueError("vnodes must be positive")
        self.vnodes = vnodes
        self._positions: list[int] = []  # sorted ring positions
        self._owner: dict[int, str] = {}  # position -> node
        self._weights: dict[str, int] = {}
        for node in nodes:
            self.add_node(node)

    def _points(self, node: str, weight: int) -> list[int]:
        # "node#i" is hashed rather than a random number so the ring is the
        # same on every client that knows the node list, with no coordination.
        return [stable_hash(f"{node}#{i}") for i in range(self.vnodes * weight)]

    def add_node(self, node: str, weight: int = 1) -> None:
        """Place ``node`` on the ring at ``vnodes * weight`` points."""
        if node in self._weights:
            raise ValueError(f"node {node!r} already on the ring")
        if weight <= 0:
            raise ValueError("weight must be positive")
        added = []
        for point in self._points(node, weight):
            # A 64-bit collision is astronomically unlikely; if it ever happens
            # the first owner keeps the point, so lookups stay deterministic.
            if point in self._owner:
                continue
            self._owner[point] = node
            added.append(point)
        # One sort of the merged list instead of an insort per point, which
        # would be O(points) each and O(points^2) for the whole node.
        self._positions = sorted(self._positions + added)
        self._weights[node] = weight

    def remove_node(self, node: str) -> None:
        """Take ``node`` off the ring; its keys fall to the next nodes clockwise."""
        if node not in self._weights:
            raise KeyError(node)
        weight = self._weights.pop(node)
        for point in self._points(node, weight):
            if self._owner.get(point) == node:
                del self._owner[point]
        self._positions = [p for p in self._positions if p in self._owner]

    def shard_for(self, key: object) -> str:
        """The first node clockwise from ``key``'s position."""
        if not self._positions:
            raise LookupError("the ring has no nodes")
        index = bisect.bisect_right(self._positions, stable_hash(key))
        # Past the last point we wrap around to the first: it is a ring. Without
        # the modulo, keys hashing above the highest point raise IndexError;
        # see test_ring_lookup_wraps_around_past_last_point.
        return self._owner[self._positions[index % len(self._positions)]]

    def preference_list(self, key: object, n: int) -> list[str]:
        """The first ``n`` distinct nodes clockwise from ``key``: where replicas go."""
        if n < 1:
            raise ValueError("need at least one replica")
        if n > len(self._weights):
            raise ValueError("not enough nodes for that many replicas")
        start = bisect.bisect_right(self._positions, stable_hash(key))
        found: list[str] = []
        for step in range(len(self._positions)):
            node = self._owner[self._positions[(start + step) % len(self._positions)]]
            if node not in found:
                found.append(node)
                if len(found) == n:
                    break
        return found

    @property
    def shard_names(self) -> list[str]:
        """Nodes on the ring, sorted by name."""
        return sorted(self._weights)

    def copy(self) -> ConsistentHashRing:
        """An independent ring with the same nodes and weights."""
        ring = ConsistentHashRing(vnodes=self.vnodes)
        for node, weight in self._weights.items():
            ring.add_node(node, weight)
        return ring

    def __len__(self) -> int:
        """Number of points on the ring (nodes x vnodes x weight)."""
        return len(self._positions)
