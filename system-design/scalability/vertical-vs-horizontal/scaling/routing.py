"""How requests and data are split over nodes: round robin, modulo, consistent hashing, slots.

* :class:`RoundRobin` is what a plain load balancer does for stateless
  replicas: every replica gets every key, in turn.
* :class:`ModuloRouter` sends key ``k`` to ``nodes[hash(k) % N]``. Simple, but
  going from 4 to 5 nodes changes ``hash % N`` for about 4 keys in 5, so
  almost every cached entry and every stored row is on the wrong node.
* :class:`ConsistentHashRing` places each node at ``vnodes`` points on a hash
  ring and sends a key to the first point clockwise. Adding a fifth node moves
  only the keys that now fall before its points: about 1/5. Virtual nodes even
  out the share of each node.
* :class:`SlotRouter` hashes keys into a fixed number of slots and keeps a
  slot table. Adding a node moves whole slots, exactly ``slots / N`` of them,
  and the table can be changed slot by slot while data is copied (the scheme
  of Redis Cluster and many sharded databases).

Every router uses :func:`stable_hash` (MD5), never Python's ``hash()``, which
is salted per process: two app replicas would route the same product to
different places (``test_routing_must_not_use_pythons_salted_hash``).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import bisect
import hashlib
import itertools
import threading
from collections.abc import Iterable, Sequence


def stable_hash(key: str) -> int:
    """A 64-bit hash that is the same in every process and on every machine."""
    return int.from_bytes(hashlib.md5(key.encode()).digest()[:8], "big")


class RoundRobin:
    """Stateless load balancing: replica after replica, ignoring the key."""

    name = "round robin"

    def __init__(self, nodes: Sequence[str]) -> None:
        """Rotate over ``nodes``."""
        self.nodes = list(nodes)
        self._next = itertools.count()
        self._lock = threading.Lock()

    def route(self, key: str | None = None) -> str:
        """The next replica (the key is ignored)."""
        with self._lock:
            return self.nodes[next(self._next) % len(self.nodes)]

    def remove_node(self, node: str) -> None:
        """Stop sending to ``node`` (a failed health check)."""
        self.nodes.remove(node)


class ModuloRouter:
    """``hash(key) % N``: fine until N changes."""

    name = "hash mod N"

    def __init__(self, nodes: Sequence[str]) -> None:
        """Route over ``nodes`` in this order."""
        self.nodes = list(nodes)

    def route(self, key: str) -> str:
        """The node that owns ``key``."""
        return self.nodes[stable_hash(key) % len(self.nodes)]

    def add_node(self, node: str) -> None:
        """Append a node; most keys change owner."""
        self.nodes.append(node)

    def remove_node(self, node: str) -> None:
        """Drop a node; most keys change owner."""
        self.nodes.remove(node)


class ConsistentHashRing:
    """A hash ring with ``vnodes`` points per node."""

    name = "consistent hashing"

    def __init__(self, nodes: Iterable[str], vnodes: int = 128) -> None:
        """Place every node at ``vnodes`` points."""
        if vnodes < 1:
            raise ValueError("vnodes must be at least 1")
        self.vnodes = vnodes
        self._points: list[int] = []
        self._owner: dict[int, str] = {}
        self.nodes: list[str] = []
        for node in nodes:
            self.add_node(node)

    def add_node(self, node: str) -> None:
        """Add ``node``: it takes over the arcs just before its points."""
        if node in self.nodes:
            raise ValueError(f"{node} is already on the ring")
        self.nodes.append(node)
        for i in range(self.vnodes):
            point = stable_hash(f"{node}#{i}")
            if point in self._owner:  # a 64-bit collision; skip the point
                continue
            bisect.insort(self._points, point)
            self._owner[point] = node

    def remove_node(self, node: str) -> None:
        """Remove ``node``: its arcs go to the next point clockwise."""
        self.nodes.remove(node)
        keep = [p for p in self._points if self._owner[p] != node]
        for p in self._points:
            if self._owner[p] == node:
                del self._owner[p]
        self._points = keep

    def route(self, key: str) -> str:
        """The first node clockwise from ``key``'s hash."""
        if not self._points:
            raise LookupError("the ring is empty")
        i = bisect.bisect_right(self._points, stable_hash(key)) % len(self._points)
        return self._owner[self._points[i]]

    def successors(self, key: str, count: int) -> list[str]:
        """The first ``count`` distinct nodes clockwise (owner first): retry and replica targets."""
        out: list[str] = []
        if not self._points:
            return out
        i = bisect.bisect_right(self._points, stable_hash(key))
        for step in range(len(self._points)):
            node = self._owner[self._points[(i + step) % len(self._points)]]
            if node not in out:
                out.append(node)
                if len(out) == min(count, len(self.nodes)):
                    break
        return out


class SlotRouter:
    """``hash(key) % slots`` and a slot table; rebalancing moves whole slots."""

    name = "fixed slots"

    def __init__(self, nodes: Sequence[str], slots: int = 1024) -> None:
        """Deal ``slots`` slots out to ``nodes`` in contiguous ranges."""
        if slots < len(nodes):
            raise ValueError("need at least one slot per node")
        self.slots = slots
        self.nodes = list(nodes)
        self.table = [self.nodes[i * len(self.nodes) // slots] for i in range(slots)]

    def slot_of(self, key: str) -> int:
        """The slot of ``key`` (never changes)."""
        return stable_hash(key) % self.slots

    def route(self, key: str) -> str:
        """The node that owns ``key``'s slot."""
        return self.table[self.slot_of(key)]

    def add_node(self, node: str) -> list[int]:
        """Give ``node`` an equal share by taking slots from the fullest nodes; returns the moved slots."""
        self.nodes.append(node)
        target = self.slots // len(self.nodes)
        moved: list[int] = []
        while len(moved) < target:
            counts = {n: 0 for n in self.nodes}
            for owner in self.table:
                counts[owner] += 1
            donor = max(self.nodes, key=lambda n: (counts[n], -self.nodes.index(n)))
            slot = max(i for i, owner in enumerate(self.table) if owner == donor)  # take from the end
            self.table[slot] = node
            moved.append(slot)
        return sorted(moved)

    def owned(self, node: str) -> int:
        """How many slots ``node`` owns."""
        return sum(1 for owner in self.table if owner == node)


def moved_share(before: dict[str, str], after: dict[str, str]) -> float:
    """Share of keys whose owner changed between two placements."""
    return sum(1 for k in before if before[k] != after[k]) / len(before) if before else 0.0
