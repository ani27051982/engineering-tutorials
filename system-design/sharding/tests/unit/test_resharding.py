"""Unit tests for example 7: online resharding end to end and hot-shard splits.

Author: Animesh Kumar Dubey
"""

from collections import Counter

import pytest

from sharding import Cluster, Phase, ReshardJob, ShardMap, plan_hot_split, slot_of
from sharding.clock import VirtualClock
from sharding.node import Record
from sharding.resharding import ReshardError

pytestmark = pytest.mark.unit


@pytest.fixture
def loaded():
    cluster = Cluster(["s0", "s1", "s2", "s3"])
    router = cluster.router(clock=VirtualClock())
    for i in range(2_000):
        router.put(f"k{i}", i)
    cluster.add_node("s4")
    return cluster, router


def expected_value(i):
    if i % 97 == 0:
        return None
    return -i if i % 3 == 0 else i


def check_all(router):
    for i in range(2_000):
        record = router.get(f"k{i}")
        want = expected_value(i)
        assert (record is None) if want is None else (record.value == want), f"k{i}"


def test_end_to_end_move_with_writes_in_every_phase(loaded):
    cluster, router = loaded
    stale = cluster.router(name="stale", clock=VirtualClock())  # never refreshed by hand
    job = ReshardJob(cluster.map_service, cluster.nodes, 512, 1024, "s4", batch_size=40)
    job.start()
    job.copy_batch()
    for i in range(0, 2_000, 3):  # dual writes while the backfill is half done
        router.put(f"k{i}", -i)
    job.backfill()
    for i in range(0, 2_000, 97):  # deletes after the backfill: only the mirror carries them
        router.delete(f"k{i}")
    report = job.verify()
    assert report.ok and report.source_keys == report.target_keys > 0
    assert job.phase is Phase.VERIFIED
    new_version = job.cutover()
    assert new_version == 2 and cluster.shard_map.shard_for_slot(600) == "s4"
    check_all(stale)  # a stale router is redirected, never served stale data
    assert stale.map.version == 2
    dropped = job.cleanup()
    assert dropped == report.source_keys and job.phase is Phase.DONE
    assert cluster.nodes["s0"].checksums(512, 1024) == {}
    check_all(router)
    assert sum(cluster.distribution().values()) == 2_000 - len(range(0, 2_000, 97))


def test_backfill_resumes_from_its_cursor_after_a_crash(loaded):
    cluster, _ = loaded
    job = ReshardJob(cluster.map_service, cluster.nodes, 0, 1024, "s4", batch_size=50)
    job.start()
    job.copy_batch()
    job.copy_batch()
    saved = job.state()  # what a real job persists after each batch
    del job  # the job process dies here
    resumed = ReshardJob.resume(saved, cluster.map_service, cluster.nodes, batch_size=50)
    assert resumed.cursor == tuple(saved["cursor"])
    before = cluster.nodes["s4"].copies_in
    resumed.backfill()
    # The crash came between two batches, so nothing is copied twice. A crash
    # inside a batch would repeat that batch, which changes nothing.
    assert cluster.nodes["s4"].copies_in - before == resumed.copied - 100
    assert resumed.verify().ok


def test_verify_detects_divergence_and_repairs_it(loaded):
    cluster, router = loaded
    job = ReshardJob(cluster.map_service, cluster.nodes, 0, 1024, "s4")
    job.start()
    job.backfill()
    # The mirror misses a write (target briefly down) and a stray copy appears.
    cluster.nodes["s4"].down = True
    key = next(f"k{i}" for i in range(2_000) if slot_of(f"k{i}") < 1024)
    router.put(key, "fresh")
    cluster.nodes["s4"].down = False
    assert cluster.nodes["s0"].mirror_failures == 1
    first = job.compare()
    assert first.mismatched_slots == [slot_of(key)]
    report = job.verify()
    assert report.ok and report.repaired_slots == [slot_of(key)]
    assert cluster.nodes["s4"].data[key].value == "fresh"


def test_cutover_refuses_when_final_checksum_differs(loaded):
    cluster, _ = loaded
    job = ReshardJob(cluster.map_service, cluster.nodes, 0, 1024, "s4")
    job.start()
    job.backfill()
    job.verify()
    job.begin_cutover()
    key = next(k for k in cluster.nodes["s4"].data)
    cluster.nodes["s4"].data[key] = Record("corrupt", 99)  # bit rot on the target
    with pytest.raises(ReshardError):
        job.finish_cutover()
    assert cluster.shard_map.version == 1 and job.phase is Phase.VERIFIED
    assert cluster.nodes["s0"].frozen == []  # never left frozen


def test_rollback_before_cutover_drops_the_copy(loaded):
    cluster, router = loaded
    job = ReshardJob(cluster.map_service, cluster.nodes, 0, 1024, "s4")
    job.start()
    job.backfill()
    job.rollback()
    assert job.phase is Phase.ROLLED_BACK
    assert cluster.nodes["s4"].data == {} and cluster.nodes["s0"].mirrors == []
    assert cluster.shard_map.version == 1
    router.put("k1", "still fine")
    assert router.get("k1").value == "still fine"


def test_rollback_after_cutover_keeps_writes_made_on_the_new_shard(loaded):
    cluster, router = loaded
    job = ReshardJob(cluster.map_service, cluster.nodes, 0, 1024, "s4")
    job.start()
    job.backfill()
    job.verify()
    job.cutover()
    moved = [f"k{i}" for i in range(2_000) if slot_of(f"k{i}") < 1024]
    for key in moved:
        router.put(key, "written on s4")
    job.rollback()
    assert cluster.shard_map.version == 3 and cluster.shard_map.shard_for(moved[0]) == "s0"
    for key in moved:
        assert router.get(key).value == "written on s4"
    assert cluster.nodes["s4"].data == {}


def test_steps_out_of_order_are_refused(loaded):
    cluster, _ = loaded
    job = ReshardJob(cluster.map_service, cluster.nodes, 0, 1024, "s4")
    with pytest.raises(ReshardError):
        job.cutover()
    job.start()
    with pytest.raises(ReshardError):
        job.verify()  # backfill not finished
    with pytest.raises(ReshardError):
        ReshardJob(cluster.map_service, cluster.nodes, 1000, 1100, "s4")  # spans s0 and s1


def test_jobs_on_different_ranges_both_finish(loaded):
    """Jobs that overlap are refused: see test_overlapping_moves_are_refused_and_lose_no_key."""
    cluster, _ = loaded
    cluster.add_node("s5")
    a = ReshardJob(cluster.map_service, cluster.nodes, 0, 512, "s4", job_id="a")
    b = ReshardJob(cluster.map_service, cluster.nodes, 1024, 1536, "s5", job_id="b")
    a.run()
    b.run()  # b re-reads the current map before its compare-and-set publish
    assert cluster.shard_map.version == 3
    assert cluster.shard_map.shard_for_slot(10) == "s4" and cluster.shard_map.shard_for_slot(1100) == "s5"


def test_hot_split_balances_load_not_slots():
    m = ShardMap.even(["s0", "s1"])
    load = Counter({s: 1 for s in range(2048)})
    load.update({s: 9 for s in range(0, 100)})  # the first 100 slots are 10x busier
    plan = plan_hot_split(m, "s0", load)
    assert plan.splittable and plan.lo == 0 and plan.hi == 2048
    assert plan.at < 1024  # cut early, where the load is
    assert abs(plan.left_load - plan.right_load) <= 10


def test_hot_split_refuses_a_single_celebrity_slot():
    m = ShardMap.even(["s0", "s1"])
    load = Counter({s: 1 for s in range(2048)})
    load[77] = 5_000
    plan = plan_hot_split(m, "s0", load)
    assert not plan.splittable and plan.hottest_slot == 77
    assert "salting" in plan.reason
    assert not plan_hot_split(m, "s1", load).splittable  # no load at all: nothing to halve


def test_split_moves_only_the_upper_half(loaded):
    cluster, _ = loaded
    load = Counter(slot_of(k) for k in cluster.nodes["s1"].data)
    plan = plan_hot_split(cluster.shard_map, "s1", load)
    before = cluster.distribution()
    job = ReshardJob(cluster.map_service, cluster.nodes, plan.at, plan.hi, "s4")
    summary = job.run()
    after = cluster.distribution()
    assert after["s1"] + after["s4"] == before["s1"]
    assert {k: v for k, v in after.items() if k not in ("s1", "s4")} == \
        {k: v for k, v in before.items() if k not in ("s1", "s4")}
    assert abs(after["s1"] - after["s4"]) < 0.2 * before["s1"]
    assert summary["phase"] == "done"
