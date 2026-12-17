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


# -- advanced part: versioned map, online resharding, cross-shard reads ----------


def _moved_cluster():
    """A cluster where slots [0, 1024) moved from s0 to s4 after a stale router cached v1."""
    from sharding import Cluster, ReshardJob
    from sharding.clock import VirtualClock

    cluster = Cluster(["s0", "s1", "s2", "s3"])
    writer = cluster.router(name="writer", clock=VirtualClock())
    for i in range(500):
        writer.put(f"k{i}", i)
    stale = cluster.router(name="stale", clock=VirtualClock())
    cluster.add_node("s4")
    job = ReshardJob(cluster.map_service, cluster.nodes, 0, 1024, "s4")
    job.start()
    job.backfill()
    job.verify()
    job.cutover()
    return cluster, writer, stale, job


def test_stale_router_write_after_cutover_is_redirected_not_lost():
    """Bug: shards did not check ownership. A router still holding map v1 wrote
    a moved key to its old shard, which accepted it; every up-to-date reader
    went to the new shard and never saw the write (a lost update). The
    ownership check turns that into WrongShard + map refresh + retry."""
    from sharding import slot_of

    cluster, writer, stale, _ = _moved_cluster()
    key = next(f"k{i}" for i in range(500) if slot_of(f"k{i}") < 1024)
    stale.put(key, "via stale router")
    assert writer.get(key).value == "via stale router"
    assert stale.last_hops == ["s0", "map", "s4"]

    # The anomaly the check prevents, reproduced with the check switched off.
    cluster2, _, stale2, _ = _moved_cluster()
    cluster2.nodes["s0"].check_ownership = False
    stale2.put(key, "lost")
    fresh = cluster2.router(name="fresh")  # any router with the current map
    assert fresh.get(key).value != "lost"


def test_backfill_copy_never_overwrites_a_newer_dual_write():
    """Bug: the backfill used a plain put. A row read by the backfill before a
    dual write, and written to the target after it, replaced the newer value."""
    from sharding import Cluster
    from sharding.node import Record

    cluster = Cluster(["s0"])
    cluster.add_node("s1")
    target = cluster.nodes["s1"]
    target.accept_incoming(0, 4096)
    assert target.apply("k", Record("new (dual write)", 5)) is True
    assert target.apply("k", Record("old (slow backfill)", 4)) is False
    assert target.data["k"].value == "new (dual write)"


def test_mirror_is_enabled_before_backfill_so_late_writes_reach_target():
    """Bug: the job started copying before turning on dual writes. A write to a
    key the backfill had already copied never reached the target, and the
    cutover served the old value."""
    from sharding import Cluster, ReshardJob, slot_of
    from sharding.clock import VirtualClock

    cluster = Cluster(["s0", "s1"])
    router = cluster.router(clock=VirtualClock())
    for i in range(300):
        router.put(f"k{i}", i)
    cluster.add_node("s2")
    job = ReshardJob(cluster.map_service, cluster.nodes, 0, 1024, "s2", batch_size=10_000)
    job.start()
    job.backfill()
    key = next(f"k{i}" for i in range(300) if slot_of(f"k{i}") < 1024)
    router.put(key, "after copy")
    assert job.verify().ok
    job.cutover()
    assert router.get(key).value == "after copy"


def test_rollback_after_cutover_loses_no_writes_thanks_to_reverse_mirror():
    """Bug: cutover switched the map and dropped the mirror. Writes then went
    only to the new shard, and rolling back to the old one silently lost them."""
    from sharding import slot_of

    cluster, writer, _, job = _moved_cluster()
    keys = [f"k{i}" for i in range(500) if slot_of(f"k{i}") < 1024]
    for key in keys:
        writer.put(key, "new")
    job.rollback()
    assert all(writer.get(key).value == "new" for key in keys)


def test_global_index_late_old_event_does_not_resurrect_old_email():
    """Bug: the index applied events in arrival order. A retried, older change
    event arriving last put the user back under their previous email."""
    from sharding.indexes import GlobalIndex
    from sharding.node import ChangeEvent
    from sharding.shard_map import ShardMap

    index = GlobalIndex("email", ShardMap.even(["a", "b"]))
    index.apply(ChangeEvent("a", "user:1", 2, {"email": "old@x"}, {"email": "new@x"}))
    index.apply(ChangeEvent("a", "user:1", 1, None, {"email": "old@x"}))  # late duplicate
    assert index.lookup("old@x") == [] and index.lookup("new@x") == ["user:1"]


def test_scatter_gather_does_not_wait_for_a_slow_shard():
    """Bug: the query waited for every shard, so one shard stuck for 30 s made
    every search take 30 s. Each shard now has a timeout and the result says
    which shards are missing."""
    from sharding import Cluster
    from sharding.indexes import scatter_gather

    cluster = Cluster(["s0", "s1", "s2"])
    cluster.nodes["s1"].extra_latency_s = 30.0
    result = scatter_gather(cluster.nodes, cluster.shard_map, lambda n: n.live_items(), timeout_s=0.05)
    assert result.latency_s == 0.05 and result.missing == ["s1"]


def test_saga_step_retried_after_lost_reply_is_applied_once():
    """Bug: the saga retried a debit whose reply was lost and debited twice. Each
    step carries an op id derived from the saga id; the shard dedups it."""
    from sharding import Cluster
    from sharding.clock import VirtualClock

    cluster = Cluster(["s0", "s1"])
    router = cluster.router(clock=VirtualClock())
    router.put("acct", 100)
    debit = lambda balance: balance - 30  # noqa: E731
    router.mutate("acct", debit, op_id="saga-1:debit")
    router.mutate("acct", debit, op_id="saga-1:debit")  # the retry
    assert router.get("acct").value == 70
