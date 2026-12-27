"""Sharding a cache across nodes with consistent hashing.

One cache node holds tens of gigabytes and serves a few hundred thousand
operations per second. Past that, keys are spread over many nodes, and the
*client* decides which node owns a key (memcached clients, Twemproxy,
mcrouter; Redis Cluster does the same with 16,384 hash slots).

Routing by ``hash(key) % N`` is simple but changes the owner of almost every
key when N changes: adding a fifth node to four moves about 80% of keys, which
for a cache means 80% misses at once, all landing on the database.
Consistent hashing places every node at many points ("virtual nodes") on a
ring of hash values; a key belongs to the first node point clockwise from
the key's hash. Adding or removing one node moves only the keys in that
node's arcs, about 1/N of them.

What a node loss does to the database: every key owned by the lost node is a
miss until it is reloaded on its new owner. With N nodes and hit ratio h, the
database load jumps from ``qps * (1 - h)`` to about
``qps * (1 - h) + qps * h / N`` and decays as the new owners warm up.
:mod:`caching.simulation` measures that spike on a virtual clock.

Hot keys are the limit of sharding: one key always lives on one node, so a
key with 5% of all traffic puts 5% of the load on one node whatever N is.
The hot-keys lesson covers the fixes (key replication, a local L1 cache).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import bisect
import hashlib
import threading
from collections import Counter
from collections.abc import Callable, Hashable, Iterable
from typing import Any

from caching.lru import LRUCache
from caching.stats import CacheStats

_MISSING = object()


def ring_hash(value: str) -> int:
    """Stable 64-bit position on the ring (first 8 bytes of MD5, like ketama)."""
    return int.from_bytes(hashlib.md5(value.encode()).digest()[:8], "big")


class HashRing:
    """Consistent hash ring with ``vnodes`` points per node.

    Not thread-safe while nodes join or leave (its two lists change one after
    the other); :class:`ShardedCache` puts a lock around it.
    """

    def __init__(self, nodes: Iterable[str] = (), vnodes: int = 160) -> None:
        """Create a ring holding ``nodes``; 160 points per node as in ketama."""
        if vnodes <= 0:
            raise ValueError("vnodes must be positive")
        self.vnodes = vnodes
        self._points: list[int] = []
        self._owners: list[str] = []
        self._nodes: set[str] = set()
        for node in nodes:
            self.add_node(node)

    @property
    def nodes(self) -> list[str]:
        """Node names, sorted."""
        return sorted(self._nodes)

    def add_node(self, node: str) -> None:
        """Place ``node`` at ``vnodes`` points on the ring."""
        if node in self._nodes:
            raise ValueError(f"{node} is already on the ring")
        self._nodes.add(node)
        for i in range(self.vnodes):
            point = ring_hash(f"{node}#{i}")
            at = bisect.bisect_left(self._points, point)
            self._points.insert(at, point)
            self._owners.insert(at, node)

    def remove_node(self, node: str) -> None:
        """Take ``node`` off the ring; its arcs fall to the next points clockwise."""
        if node not in self._nodes:
            raise KeyError(node)
        self._nodes.discard(node)
        keep = [(p, o) for p, o in zip(self._points, self._owners) if o != node]
        self._points = [p for p, _ in keep]
        self._owners = [o for _, o in keep]

    def node_for(self, key: Hashable) -> str:
        """Owner of ``key``: the first node point at or after the key's hash, wrapping."""
        if not self._points:
            raise LookupError("the ring has no nodes")
        at = bisect.bisect_left(self._points, ring_hash(str(key)))
        return self._owners[at % len(self._owners)]


class ModuloRouter:
    """``hash(key) % N`` routing, kept only to compare key movement with the ring."""

    def __init__(self, nodes: Iterable[str]) -> None:
        """Route over ``nodes`` in the given order."""
        self.nodes = list(nodes)

    def node_for(self, key: Hashable) -> str:
        """Owner of ``key``."""
        return self.nodes[ring_hash(str(key)) % len(self.nodes)]


def moved_fraction(keys: Iterable[Hashable], before, after) -> float:
    """Share of ``keys`` whose owner differs between two routers."""
    keys = list(keys)
    moved = sum(1 for k in keys if before.node_for(k) != after.node_for(k))
    return moved / len(keys) if keys else 0.0


def load_by_node(trace: Iterable[Hashable], router) -> dict[str, int]:
    """Requests per node when ``trace`` is routed by ``router`` (shows hot-key skew)."""
    return dict(sorted(Counter(router.node_for(k) for k in trace).items()))


class ShardedCache:
    """A cache spread over named nodes, routed by a :class:`HashRing`.

    Each node is an independent cache (LRU by default) with its own capacity,
    like separate memcached processes. ``fail_node`` simulates a crash: the
    node leaves the ring and its contents are gone. ``add_node`` joins an
    empty node. Same ``get``/``put``/``delete`` interface as one cache, so the
    simulation can drive it like any other cache.

    Thread-safe: one lock covers the routing and the operation, so no call
    reaches a node that has just left, or leaves a copy on a node that no
    longer owns the key.
    """

    def __init__(
        self,
        nodes: Iterable[str],
        capacity_per_node: int,
        factory: Callable[[int], Any] = LRUCache,
        vnodes: int = 160,
    ) -> None:
        """Create one cache of ``capacity_per_node`` per node."""
        self.capacity_per_node = capacity_per_node
        self._factory = factory
        self.ring = HashRing(vnodes=vnodes)
        self.shards: dict[str, Any] = {}
        self.failed: list[str] = []
        self._lock = threading.RLock()
        for node in nodes:
            self.add_node(node)

    def add_node(self, node: str) -> None:
        """Join an empty node; it takes over about 1/N of the keys (they miss once).

        The old owners drop their copies of those keys. Left there, a copy
        would miss every later delete, and it would be served again, long out
        of date, as soon as the new node failed. Real cache servers cannot do
        this for you: there, a TTL on every entry bounds that risk.
        """
        shard = self._factory(self.capacity_per_node)
        with self._lock:
            self.ring.add_node(node)
            for old in self.shards.values():
                for key in old.keys():
                    if self.ring.node_for(key) == node:
                        old.delete(key)
            self.shards[node] = shard

    def fail_node(self, node: str) -> int:
        """Crash ``node``: drop it from the ring and lose its entries. Returns entries lost."""
        with self._lock:
            self.ring.remove_node(node)
            lost = len(self.shards.pop(node))
            self.failed.append(node)
            return lost

    def node_for(self, key: Hashable) -> str:
        """The node that currently owns ``key``."""
        with self._lock:
            return self.ring.node_for(key)

    def get(self, key: Hashable, default: Any = None) -> Any:
        """Read ``key`` from its owner."""
        with self._lock:
            return self.shards[self.ring.node_for(key)].get(key, default)

    def put(self, key: Hashable, value: Any) -> None:
        """Write ``key`` to its owner."""
        with self._lock:
            self.shards[self.ring.node_for(key)].put(key, value)

    def delete(self, key: Hashable) -> bool:
        """Delete ``key`` from its owner."""
        with self._lock:
            return self.shards[self.ring.node_for(key)].delete(key)

    @property
    def stats(self) -> CacheStats:
        """Counters summed over the live nodes."""
        total = CacheStats()
        with self._lock:
            for shard in self.shards.values():
                for field in ("hits", "misses", "evictions", "expirations"):
                    setattr(total, field, getattr(total, field) + getattr(shard.stats, field))
        return total

    def __len__(self) -> int:
        with self._lock:
            return sum(len(s) for s in self.shards.values())

    def __contains__(self, key: object) -> bool:
        with self._lock:
            return key in self.shards[self.ring.node_for(key)]  # type: ignore[arg-type]
