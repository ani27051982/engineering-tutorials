"""Integration: routers, the store and the rebalancer used together.

Author: Animesh Kumar Dubey
"""

import pytest

from sharding import (
    ConsistentHashRing,
    DirectoryRouter,
    ModuloRouter,
    RangeRouter,
    Rebalancer,
    ShardedKeyValueStore,
    movement_report,
)

pytestmark = pytest.mark.integration


def fill(store, keys):
    for k in keys:
        store.put(k, f"value-of-{k}")


def assert_all_readable(store, keys):
    assert all(store.get(k) == f"value-of-{k}" for k in keys)


def test_migrate_from_mod_n_to_consistent_hashing():
    """A common real-world move: replace mod-N before the next scale-out."""
    keys = [f"user:{i}" for i in range(2_000)]
    store = ShardedKeyValueStore(ModuloRouter(["s0", "s1", "s2"]))
    fill(store, keys)
    ring = ConsistentHashRing(["s0", "s1", "s2"], vnodes=100)
    Rebalancer(store, ring, batch_size=200).finish()
    assert_all_readable(store, keys)
    # After the switch, adding a shard is cheap.
    bigger = ring.copy()
    bigger.add_node("s3")
    rebalancer = Rebalancer(store, bigger, batch_size=200)
    assert len(rebalancer.plan) < 0.35 * len(keys)
    rebalancer.finish()
    assert_all_readable(store, keys)


def test_split_hot_range_moves_only_that_range():
    keys = [f"{c}{i}" for c in "abcdefghijklmnopqrstuvwxyz" for i in range(20)]
    router = RangeRouter(["i", "r"], ["r0", "r1", "r2"])
    store = ShardedKeyValueStore(router)
    fill(store, keys)
    split = router.split("r1", "m", "r1b")
    report = movement_report(keys, router, split)
    assert report.moved == sum(1 for k in keys if "m" <= k < "r")
    Rebalancer(store, split, batch_size=25).finish()
    assert_all_readable(store, keys)
    assert set(store.shards["r1b"].data) == {k for k in keys if "m" <= k < "r"}


def test_directory_moves_one_tenant_without_touching_others():
    directory = DirectoryRouter(["shared-1", "shared-2"])
    keys = [f"{tenant}:{i}" for tenant in ("acme", "globex", "initech", "bigcorp") for i in range(25)]
    store = ShardedKeyValueStore(directory)
    fill(store, keys)

    moved_directory = directory.copy()
    moved_directory.add_shard("dedicated")
    moved_directory.assign("bigcorp", "dedicated")
    report = movement_report(keys, directory, moved_directory)
    assert report.moved == 25  # exactly bigcorp's keys

    Rebalancer(store, moved_directory, batch_size=10).finish()
    assert_all_readable(store, keys)
    assert set(store.shards["dedicated"].data) == {f"bigcorp:{i}" for i in range(25)}


def test_ring_replicas_spread_over_distinct_shards():
    ring = ConsistentHashRing([f"n{i}" for i in range(5)], vnodes=50)
    stores = {name: ShardedKeyValueStore(ModuloRouter([name])) for name in ring.shard_names}
    for i in range(200):
        for node in ring.preference_list(f"k{i}", 3):
            stores[node].put(f"k{i}", i)
    # Losing any single node still leaves two copies of every key.
    for lost in ring.shard_names:
        for i in range(200):
            copies = sum(1 for n, s in stores.items() if n != lost and s.get(f"k{i}") == i)
            assert copies >= 2
