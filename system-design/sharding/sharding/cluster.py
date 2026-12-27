"""Wiring: a map service, its shard nodes and routers, built in one call.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Iterable

from sharding.metrics import Registry
from sharding.node import ShardNode
from sharding.query_router import QueryRouter
from sharding.shard_map import NUM_SLOTS, ShardMap, ShardMapService


class Cluster:
    """Shard nodes that learn ownership from one :class:`ShardMapService`."""

    def __init__(
        self,
        shards: Iterable[str],
        num_slots: int = NUM_SLOTS,
        index_fields: Iterable[str] = (),
        metrics: Registry | None = None,
        latency_s: float = 0.001,
    ) -> None:
        """Create the nodes and an even map over ``shards`` (version 1)."""
        shards = list(shards)
        self.num_slots = num_slots
        self.index_fields = tuple(index_fields)
        self.latency_s = latency_s
        self.metrics = metrics or Registry()
        self.map_service = ShardMapService(ShardMap.even(shards, num_slots))
        self.nodes: dict[str, ShardNode] = {}
        for name in shards:
            self.add_node(name)

    def add_node(self, name: str) -> ShardNode:
        """Start a new, empty node (it owns nothing until a map gives it slots)."""
        if name in self.nodes:
            raise ValueError(f"node {name!r} exists")
        node = ShardNode(name, self.num_slots, self.index_fields, self.latency_s)
        # Subscribe first: a map published between the two calls is then not missed.
        self.map_service.subscribe(node.on_map)
        node.on_map(self.map_service.current)
        self.nodes[name] = node
        return node

    @property
    def shard_map(self) -> ShardMap:
        """The current map (without counting a fetch)."""
        return self.map_service.current

    def router(self, **kwargs) -> QueryRouter:
        """A new router sharing this cluster's metrics registry."""
        kwargs.setdefault("metrics", self.metrics)
        return QueryRouter(self.map_service, self.nodes, **kwargs)

    def distribution(self) -> dict[str, int]:
        """Live keys per node in the slots it owns, sorted by node name."""
        return {name: self.nodes[name].live_count() for name in sorted(self.nodes)}
