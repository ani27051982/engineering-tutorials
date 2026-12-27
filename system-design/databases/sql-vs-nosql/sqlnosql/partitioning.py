"""Routing: which node holds a routing key, and what one operation costs each node.

Every store tags what it reads and writes with a routing key (``u:u0042``,
``pr:p0007``, ``USER#u0042``, ``DAY#90#3`` ...). A :class:`HashRing` maps
keys to nodes (consistent hashing with virtual nodes, BLAKE2b so every
process agrees), and :class:`Router` splits one operation's
:class:`~sqlnosql.cost.Cost` into per-node work:

* keys on one node: a single-shard operation;
* keys on several nodes: a **cross-shard** operation (a write there needs a
  distributed commit: one more round trip and one more request per participant);
* ``scatter=True`` (the query had no partition key): every node gets a
  request, even the ones that hold nothing (**scatter-gather**).

A product's reviews are kept on their product's node (``CO_LOCATED``), as
:class:`~sqlnosql.sharded_sql.ShardedSql` stores them: a page that shows both
asks one node.

``replicated`` prefixes model reference tables copied to every shard (the
product catalogue in sharded SQL): reads are served by the operation's home
node, writes go to every node.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import bisect
import hashlib
from dataclasses import dataclass, field

from sqlnosql.cost import Cost


def stable_hash(key: str) -> int:
    """64-bit BLAKE2b hash: the same in every process (Python's ``hash()`` is salted per process)."""
    return int.from_bytes(hashlib.blake2b(key.encode(), digest_size=8).digest(), "big")


class HashRing:
    """Consistent hashing with ``vnodes`` points per node."""

    def __init__(self, nodes: list[str], vnodes: int = 64) -> None:
        """Place every node's virtual points on the ring."""
        if not nodes:
            raise ValueError("a ring needs at least one node")
        self.nodes = list(nodes)
        self.vnodes = vnodes
        points = sorted((stable_hash(f"{n}#{v}"), n) for n in self.nodes for v in range(vnodes))
        self._hashes = [h for h, _ in points]
        self._owners = [n for _, n in points]

    def owner(self, key: str) -> str:
        """The node that holds ``key``: the first point clockwise from its hash."""
        i = bisect.bisect_right(self._hashes, stable_hash(key)) % len(self._hashes)
        return self._owners[i]

    def with_node(self, node: str) -> HashRing:
        """A new ring with one more node (rebalancing)."""
        return HashRing([*self.nodes, node], self.vnodes)


def moved_share(keys: list[str], before: HashRing, after: HashRing) -> float:
    """Share of ``keys`` whose owner changes between two rings."""
    return sum(before.owner(k) != after.owner(k) for k in keys) / len(keys)


def mod_moved_share(keys: list[str], n_before: int, n_after: int) -> float:
    """The same for ``hash(key) % n`` placement, for comparison."""
    return sum(stable_hash(k) % n_before != stable_hash(k) % n_after for k in keys) / len(keys)


def node_names(n: int) -> list[str]:
    """``node-00`` ... ``node-<n-1>``."""
    return [f"node-{i:02d}" for i in range(n)]


#: Key prefixes placed like another prefix: the reviews of a product live beside the product.
CO_LOCATED = {"rv:": "pr:"}


def placement_key(key: str) -> str:
    """The key that is hashed onto the ring for routing key ``key``."""
    head = key[:3]
    return CO_LOCATED[head] + key[3:] if head in CO_LOCATED else key


class WriteLimiter:
    """The throughput limit of a partition key: at most ``limit`` write units in each second.

    An operation that would push any of its keys over the limit is refused as a
    whole and uses up nothing, because all its writes are one transaction.
    """

    def __init__(self, limit: int) -> None:
        """No writes yet."""
        self.limit = limit
        self._second: int | None = None
        self._used: dict[str, float] = {}

    def admit(self, at_ms: float, cost: Cost) -> bool:
        """Whether the writes of ``cost`` at time ``at_ms`` fit; count them if so. Times must not go back."""
        second = int(at_ms // 1_000)
        if second != self._second:
            self._second, self._used = second, {}
        units = cost.write_units()
        if any(self._used.get(k, 0.0) + u > self.limit for k, u in units.items()):
            return False
        for k, u in units.items():
            self._used[k] = self._used.get(k, 0.0) + u
        return True


@dataclass
class Routed:
    """One operation's work per node."""

    per_node: dict[str, list[float]] = field(default_factory=dict)  # node -> [requests, reads, writes]
    cross_shard: bool = False
    distributed_commit: bool = False
    extra_serial: int = 0  # round trips added by routing (distributed commit)


class Router:
    """Split a :class:`Cost` over the nodes of a ring."""

    def __init__(self, nodes: int, vnodes: int = 64, replicated: tuple[str, ...] = ()) -> None:
        """``replicated`` lists key prefixes copied to every node (``("pr:",)`` for the product table)."""
        self.ring = HashRing(node_names(nodes), vnodes)
        self.replicated = replicated
        self._cache: dict[str, str] = {}

    def node(self, key: str) -> str:
        """Owner of ``key`` (memoised)."""
        n = self._cache.get(key)
        if n is None:
            n = self._cache[key] = self.ring.owner(placement_key(key))
        return n

    def route(self, cost: Cost) -> Routed:
        """Work per node for one operation."""
        r = Routed()
        keys = list(cost.touched.items())
        own = [k for k, _ in keys if not k.startswith(self.replicated)] if self.replicated else [k for k, _ in keys]
        home = self.node(own[0] if own else (keys[0][0] if keys else "none"))

        def add(node: str, reads: float, writes: float) -> None:
            w = r.per_node.setdefault(node, [0.0, 0.0, 0.0])
            w[1] += reads
            w[2] += writes

        for key, (reads, writes) in keys:
            if self.replicated and key.startswith(self.replicated):
                add(home, reads, 0)
                if writes:
                    for n in self.ring.nodes:
                        add(n, 0, writes)
            else:
                add(self.node(key), reads, writes)
        if cost.scatter:
            for n in self.ring.nodes:
                r.per_node.setdefault(n, [0.0, 0.0, 0.0])
        if not r.per_node:
            r.per_node[home] = [0.0, 0.0, 0.0]
        for w in r.per_node.values():
            w[0] = 1.0
        spare = cost.round_trips - len(r.per_node)
        if spare > 0:
            r.per_node.setdefault(home, [0.0, 0.0, 0.0])[0] += spare
        r.cross_shard = len(r.per_node) > 1
        writers = [n for n, w in r.per_node.items() if w[2] > 0]
        if len(writers) > 1:
            r.distributed_commit = True
            r.extra_serial = 1  # prepare, then commit: one more round trip on the critical path
            for n in writers:
                r.per_node[n][0] += 1
        return r
