"""Sharding tutorial: five ways to split data across machines.

* :mod:`sharding.range_sharding` - contiguous key ranges.
* :mod:`sharding.modulo` - ``hash(key) % N``.
* :mod:`sharding.consistent_hash` - hash ring with virtual nodes.
* :mod:`sharding.directory` - explicit lookup table.
* :mod:`sharding.rebalancing` - measuring key movement and online resharding.

Advanced part (running it at scale):

* :mod:`sharding.shard_map` - versioned slot map and the map service.
* :mod:`sharding.node` / :mod:`sharding.query_router` - shards that refuse
  keys they do not own, and routers that refresh a stale map.
* :mod:`sharding.resharding` - dual writes, backfill cursor, checksums,
  cutover, rollback and hot-shard splits.
* :mod:`sharding.indexes` - scatter-gather, local and global secondary indexes.
* :mod:`sharding.saga` - cross-shard transfer as a saga.
* :mod:`sharding.skew` - shard-key choice under a celebrity tenant.
* :mod:`sharding.simulation` / :mod:`sharding.loadtest` - ``make load-test``.
* :mod:`sharding.service` - HTTP router service with ``GET /metrics``.

:class:`sharding.store.ShardedKeyValueStore` routes ``get``/``put`` through
any of them, and :mod:`sharding.http_api` serves it over HTTP.

Author: Animesh Kumar Dubey
"""

from sharding.cluster import Cluster
from sharding.consistent_hash import ConsistentHashRing
from sharding.directory import DirectoryRouter, tenant_of
from sharding.hashing import stable_hash
from sharding.modulo import ModuloRouter
from sharding.node import Record, ShardFrozen, ShardNode, ShardUnavailable, WrongShard
from sharding.query_router import QueryRouter, RequestFailed, RetryPolicy
from sharding.range_sharding import RangeRouter
from sharding.rebalancing import Move, MovementReport, Rebalancer, movement_report, plan_moves
from sharding.resharding import Phase, ReshardJob, plan_hot_split
from sharding.router import ShardRouter
from sharding.shard_map import NUM_SLOTS, ShardMap, ShardMapService, slot_of
from sharding.store import Shard, ShardedKeyValueStore

__all__ = [
    "NUM_SLOTS",
    "Cluster",
    "ConsistentHashRing",
    "DirectoryRouter",
    "ModuloRouter",
    "Move",
    "MovementReport",
    "Phase",
    "QueryRouter",
    "RangeRouter",
    "Rebalancer",
    "Record",
    "RequestFailed",
    "ReshardJob",
    "RetryPolicy",
    "Shard",
    "ShardFrozen",
    "ShardMap",
    "ShardMapService",
    "ShardNode",
    "ShardRouter",
    "ShardUnavailable",
    "ShardedKeyValueStore",
    "WrongShard",
    "movement_report",
    "plan_hot_split",
    "plan_moves",
    "slot_of",
    "stable_hash",
    "tenant_of",
]
