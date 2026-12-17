"""Sharding tutorial: five ways to split data across machines.

* :mod:`sharding.range_sharding` - contiguous key ranges.
* :mod:`sharding.modulo` - ``hash(key) % N``.
* :mod:`sharding.consistent_hash` - hash ring with virtual nodes.
* :mod:`sharding.directory` - explicit lookup table.
* :mod:`sharding.rebalancing` - measuring key movement and online resharding.

:class:`sharding.store.ShardedKeyValueStore` routes ``get``/``put`` through
any of them, and :mod:`sharding.http_api` serves it over HTTP.

Author: Animesh Kumar Dubey
"""

from sharding.consistent_hash import ConsistentHashRing
from sharding.directory import DirectoryRouter, tenant_of
from sharding.hashing import stable_hash
from sharding.modulo import ModuloRouter
from sharding.range_sharding import RangeRouter
from sharding.rebalancing import Move, MovementReport, Rebalancer, movement_report, plan_moves
from sharding.router import ShardRouter
from sharding.store import Shard, ShardedKeyValueStore

__all__ = [
    "ConsistentHashRing",
    "DirectoryRouter",
    "ModuloRouter",
    "Move",
    "MovementReport",
    "RangeRouter",
    "Rebalancer",
    "Shard",
    "ShardRouter",
    "ShardedKeyValueStore",
    "movement_report",
    "plan_moves",
    "stable_hash",
    "tenant_of",
]
