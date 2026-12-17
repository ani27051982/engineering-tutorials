"""Named regressions: each test guards against one bug that is easy to reintroduce.

The test name says which bug. Read the docstring before "fixing" a failure.

Author: Animesh Kumar Dubey
"""

import os
import subprocess
import sys
from pathlib import Path

import pytest

from sharding import ConsistentHashRing, ModuloRouter, RangeRouter, Rebalancer, ShardedKeyValueStore
from sharding.hashing import HASH_SPACE

pytestmark = pytest.mark.regression

FOLDER = Path(__file__).resolve().parents[2]


def test_routing_does_not_depend_on_pythonhashseed():
    """Bug: routing with the built-in ``hash()``. Python salts str hashes per
    process, so after a restart (or on another server) keys route to different
    shards and existing data becomes unreachable."""
    script = (
        "from sharding import ModuloRouter, ConsistentHashRing\n"
        "m = ModuloRouter(['a', 'b', 'c', 'd']); r = ConsistentHashRing(['a', 'b', 'c'], 20)\n"
        "print([(m.shard_for(f'k{i}'), r.shard_for(f'k{i}')) for i in range(50)])\n"
    )
    outputs = set()
    for seed in ("1", "2", "random"):
        env = {**os.environ, "PYTHONHASHSEED": seed, "PYTHONPATH": str(FOLDER)}
        result = subprocess.run(
            [sys.executable, "-c", script], env=env, cwd=FOLDER, capture_output=True, text=True, check=True
        )
        outputs.add(result.stdout)
    assert len(outputs) == 1


def test_ring_lookup_wraps_around_past_last_point(monkeypatch):
    """Bug: no modulo on the ring index. A key that hashes above the highest
    point indexed past the end of the list (IndexError) instead of wrapping
    to the first point."""
    ring = ConsistentHashRing(["a", "b"], vnodes=3)
    first_owner = ring._owner[ring._positions[0]]
    monkeypatch.setattr("sharding.consistent_hash.stable_hash", lambda key: HASH_SPACE - 1)
    assert ring.shard_for("anything") == first_owner


def test_range_boundary_key_belongs_to_upper_shard():
    """Bug: ``bisect_left`` put a key equal to a split point in the lower shard,
    while scans (and the documented ``[low, high)`` ranges) look in the upper one."""
    router = RangeRouter([100, 200], ["low", "mid", "high"])
    assert router.shard_for(100) == "mid"
    assert router.shard_for(200) == "high"
    assert router.shards_for_range(100, 101) == ["mid"]


def test_range_scan_ending_on_boundary_does_not_visit_next_shard():
    """Bug: treating the scan's exclusive upper bound as inclusive fanned every
    "up to the boundary" scan out to one extra shard."""
    router = RangeRouter([100, 200], ["low", "mid", "high"])
    assert router.shards_for_range(0, 100) == ["low"]


def test_write_during_migration_is_not_overwritten_by_stale_copy():
    """Bug: a write during the migration went to the new shard, then the
    migration copied the old value over it and the write was lost."""
    store = ShardedKeyValueStore(ModuloRouter(["a"]))
    for i in range(50):
        store.put(f"k{i}", "old")
    rebalancer = Rebalancer(store, ModuloRouter(["a", "b"]), batch_size=1)
    pending = rebalancer.plan[-1].key  # will be moved last
    store.put(pending, "new")
    rebalancer.finish()
    assert store.get(pending) == "new"


def test_delete_during_migration_is_not_resurrected():
    """Bug: delete only removed the key from its new owner; the migration then
    copied the old copy across and the deleted key came back."""
    store = ShardedKeyValueStore(ModuloRouter(["a"]))
    for i in range(50):
        store.put(f"k{i}", i)
    rebalancer = Rebalancer(store, ModuloRouter(["a", "b"]), batch_size=1)
    pending = rebalancer.plan[-1].key
    assert store.delete(pending) is True
    rebalancer.finish()
    assert store.get(pending) is None
    assert rebalancer.skipped == 1


def test_remove_then_readd_node_restores_identical_ring():
    """Bug: removing a node also dropped points of other nodes (or re-adding
    produced new positions), so a node flapping reshuffled unrelated keys."""
    ring = ConsistentHashRing(["a", "b", "c"], vnodes=50)
    before = [ring.shard_for(f"k{i}") for i in range(1_000)]
    ring.remove_node("b")
    ring.add_node("b")
    assert [ring.shard_for(f"k{i}") for i in range(1_000)] == before
