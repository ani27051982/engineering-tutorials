"""Unit tests for ShardedKeyValueStore and example 5, rebalancing.

Author: Animesh Kumar Dubey
"""

import pytest

from sharding import (
    ConsistentHashRing,
    ModuloRouter,
    Move,
    Rebalancer,
    ShardedKeyValueStore,
    movement_report,
    plan_moves,
)

pytestmark = pytest.mark.unit


def test_store_routes_put_and_get_to_the_owning_shard():
    router = ModuloRouter(["a", "b"])
    store = ShardedKeyValueStore(router)
    shard = store.put("k1", "v1")
    assert shard == router.shard_for("k1")
    assert store.shards[shard].data == {"k1": "v1"}
    assert store.get("k1") == "v1" and store.get("nope", "d") == "d"
    assert store.delete("k1") is True and store.delete("k1") is False
    assert len(store) == 0


def test_distribution_counts_keys_per_shard():
    store = ShardedKeyValueStore(ModuloRouter(["a", "b", "c"]))
    for i in range(300):
        store.put(f"k{i}", i)
    dist = store.distribution()
    assert sum(dist.values()) == 300 and list(dist) == ["a", "b", "c"]


def test_plan_moves_lists_only_keys_that_change_owner():
    old, new = ModuloRouter(["a", "b"]), ModuloRouter(["a", "b", "c"])
    keys = [f"k{i}" for i in range(100)]
    plan = plan_moves(keys, old, new)
    assert all(isinstance(m, Move) and m.source != m.target for m in plan)
    assert len(plan) == movement_report(keys, old, new).moved


def test_movement_report_percentages_and_shapes():
    report = movement_report(["x"], ModuloRouter(["a"]), ModuloRouter(["a"]))
    assert report.as_dict() == {"total": 1, "moved": 0, "percent_moved": 0.0,
                                "before": {"a": 1}, "after": {"a": 1}}
    assert movement_report([], ModuloRouter(["a"]), ModuloRouter(["a"])).percent_moved == 0.0


def test_rebalancer_moves_data_in_batches_then_switches_router():
    ring = ConsistentHashRing(["a", "b", "c"], vnodes=50)
    store = ShardedKeyValueStore(ring)
    for i in range(1_000):
        store.put(f"k{i}", i)
    bigger = ring.copy()
    bigger.add_node("d")
    rebalancer = Rebalancer(store, bigger, batch_size=50)
    assert store.migrating and 0 < len(rebalancer.plan) < 400
    rebalancer.step()
    assert rebalancer.moved == 50 and 0 < rebalancer.progress < 1
    rebalancer.finish()
    assert not store.migrating and store.router is bigger
    assert rebalancer.moved == len(rebalancer.plan)
    assert all(store.get(f"k{i}") == i for i in range(1_000))
    assert all(bigger.shard_for(k) == name for name, s in store.shards.items() for k in s.data)


def test_only_one_migration_at_a_time():
    store = ShardedKeyValueStore(ModuloRouter(["a"]))
    Rebalancer(store, ModuloRouter(["a", "b"]))
    with pytest.raises(RuntimeError):
        Rebalancer(store, ModuloRouter(["a", "b", "c"]))
    with pytest.raises(ValueError):
        Rebalancer(ShardedKeyValueStore(ModuloRouter(["a"])), ModuloRouter(["b"]), batch_size=0)
    with pytest.raises(RuntimeError):
        ShardedKeyValueStore(ModuloRouter(["a"])).complete_migration()
