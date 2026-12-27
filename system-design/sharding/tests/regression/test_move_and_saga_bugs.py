"""Named regressions, second part: bugs that lost or created data in moves, retries and sagas.

The test name says what must hold; the docstring says what the code did before.

Author: Animesh Kumar Dubey
"""

import json
import threading

import pytest

from sharding import (
    Cluster,
    ConsistentHashRing,
    Phase,
    Rebalancer,
    RequestFailed,
    ReshardJob,
    ShardedKeyValueStore,
    ShardUnavailable,
    WrongShard,
    slot_of,
)
from sharding.clock import VirtualClock
from sharding.indexes import GlobalIndex, GlobalIndexer, find_by_global_index, find_by_local_index
from sharding.node import OpIdReused
from sharding.query_router import CrossShard
from sharding.resharding import ReshardError
from sharding.saga import CoordinatorCrash, SagaConflict, SagaLog, TransferSaga, local_transfer
from sharding.shard_map import StaleMapVersion

pytestmark = pytest.mark.regression


@pytest.fixture
def cluster():
    """s0 and s1 with 400 keys, and an empty s2."""
    c = Cluster(["s0", "s1"], index_fields=("email",))
    router = c.router(clock=VirtualClock())
    for i in range(400):
        router.put(f"k{i}", i)
    c.add_node("s2")
    return c


@pytest.fixture
def router(cluster):
    return cluster.router(name="app", clock=VirtualClock())


def key_in(lo, hi, prefix="k"):
    return next(f"{prefix}{i}" for i in range(100_000) if lo <= slot_of(f"{prefix}{i}") < hi)


def ready_to_cut_over(cluster, lo=0, hi=1024, target="s2"):
    job = ReshardJob(cluster.map_service, cluster.nodes, lo, hi, target)
    job.start()
    job.backfill()
    assert job.verify().ok
    return job


# -- op ids -----------------------------------------------------------------------


def test_op_ids_move_with_their_slots(cluster, router):
    """Bug: the op-id table stayed on the old shard. A debit that was retried
    after its account had moved was applied a second time."""
    a, b = key_in(0, 1024, "acct:"), key_in(2048, 4096, "acct:")
    router.put(a, 100)
    router.put(b, 50)
    log = SagaLog()
    with pytest.raises(CoordinatorCrash):
        TransferSaga(router, log, crash_after="debit").transfer("t1", a, b, 30)
    log.write("t1", state="started")  # the crash came before this state was logged
    job = ready_to_cut_over(cluster)
    job.cutover()
    assert router.mutate(a, lambda balance: balance - 30, "t1:debit", fingerprint="debit:30").value == 70
    router.put(a, 71, op_id="after-the-move")
    job.rollback()  # and the way back, with an id that only the new shard has seen
    assert router.put(a, 71, op_id="after-the-move").version == 3
    assert TransferSaga(router, log).resume("t1") == "committed"
    assert (router.get(a).value, router.get(b).value) == (71, 80)


def test_two_routers_without_names_do_not_swallow_each_others_writes(cluster):
    """Bug: a write without an op id used the router's request id ("router-1")
    as one. A second router counts from 1 too, so its first write was taken for
    a repeat: dropped, and answered with the other router's record."""
    key = key_in(0, 1024)
    other = key_in(0, 1024, "other")
    assert cluster.router().put(key, "A").value == "A"
    assert cluster.router().put(other, "B").value == "B"
    assert cluster.router().put(key, "C").value == "C"
    assert cluster.router().get(other).value == "B"


def test_op_id_belongs_to_one_key_and_one_body(cluster, router):
    """Bug: the id alone decided. Reusing it for another key on the same shard
    answered with the first key's value and stored nothing."""
    first, second = key_in(0, 1024, "a"), key_in(0, 1024, "b")
    router.put(first, 1, op_id="K1")
    assert router.put(second, 2, op_id="K1").value == 2 and router.get(second).value == 2
    with pytest.raises(OpIdReused):
        cluster.nodes["s0"].put(first, "another body", op_id="K1")
    with pytest.raises(RequestFailed) as err:
        router.delete(first, op_id="K1")
    assert err.value.reason == "op_id_reused" and router.get(first).value == 1


# -- sagas ------------------------------------------------------------------------


@pytest.fixture
def bank(cluster, router):
    a, b = key_in(0, 1024, "acct:"), key_in(2048, 4096, "acct:")
    router.put(a, 100)
    router.put(b, 50)
    return cluster, router, a, b, lambda: router.get(a).value + router.get(b).value


def test_saga_that_began_to_refund_never_credits_again(bank):
    """Bug: resume() started the saga over. The refund was already done, the
    destination was back, and the credit now succeeded: 30 appeared from nowhere."""
    cluster, router, a, b, total = bank
    log = SagaLog()
    cluster.nodes["s1"].down = True
    with pytest.raises(CoordinatorCrash):
        TransferSaga(router, log, crash_after="refund").transfer("t1", a, b, 30)
    cluster.nodes["s1"].down = False
    assert log.state("t1") == "compensating"
    assert TransferSaga(router, log).resume("t1") == "compensated"
    assert (router.get(a).value, total()) == (100, 150)


def test_credit_done_before_a_crash_is_not_refunded(bank):
    """Bug: the coordinator died after the credit and before logging it. On
    resume the destination was down, so the saga refunded money it had already
    paid out. Now it stays open until that shard answers."""
    cluster, router, a, b, total = bank
    log = SagaLog()
    with pytest.raises(CoordinatorCrash):
        TransferSaga(router, log, crash_after="credit").transfer("t1", a, b, 30)
    cluster.nodes["s1"].down = True
    with pytest.raises(RequestFailed):
        TransferSaga(router, log).resume("t1")
    assert log.state("t1") == "debited" and router.get(a).value == 70
    cluster.nodes["s1"].down = False
    assert TransferSaga(router, log).resume("t1") == "committed"
    assert (router.get(b).value, total()) == (80, 150)


def test_saga_id_belongs_to_one_transfer(bank):
    """Bug: a second call with the same id and another amount overwrote the
    logged amount after a crash: 10 was debited and 1,000 credited."""
    _, router, a, b, total = bank
    log = SagaLog()
    with pytest.raises(CoordinatorCrash):
        TransferSaga(router, log, crash_after="debit").transfer("t1", a, b, 10)
    with pytest.raises(SagaConflict):
        TransferSaga(router, log).transfer("t1", a, b, 1_000)
    assert TransferSaga(router, log).resume("t1") == "committed" and total() == 150


def test_only_one_coordinator_runs_a_saga(bank):
    """Bug: two coordinators on one saga could pay out both the credit and the refund."""
    _, router, a, b, total = bank
    log = SagaLog()
    with log.owned("t1"), pytest.raises(SagaConflict):
        TransferSaga(router, log).transfer("t1", a, b, 30)
    assert TransferSaga(router, log).transfer("t1", a, b, 30) == "committed" and total() == 150


def test_local_transfer_refuses_the_same_account_and_bad_amounts(router):
    """Bug: a transfer to itself kept only the credit (100 became 140), and a
    negative amount pulled money out of the destination."""
    router.put("{acme}:wallet", 100)
    router.put("{acme}:escrow", 50)
    for source, destination, amount in (("{acme}:wallet", "{acme}:wallet", 40), ("{acme}:wallet", "{acme}:escrow", -50),
                                        ("{acme}:wallet", "{acme}:escrow", 0), ("{acme}:wallet", "{acme}:escrow", 0.5)):
        with pytest.raises(ValueError):
            local_transfer(router, source, destination, amount, op_id="t")
    assert (router.get("{acme}:wallet").value, router.get("{acme}:escrow").value) == (100, 50)


# -- two jobs, and failures around the cutover ----------------------------------------


def test_overlapping_moves_are_refused_and_lose_no_key(cluster, router):
    """Bug: two jobs planned from the same map with overlapping ranges both
    finished. The second copied from a shard that had already given the rows
    away, and took over the slots without them."""
    cluster.add_node("s3")
    a = ReshardJob(cluster.map_service, cluster.nodes, 0, 512, "s2", job_id="a")
    b = ReshardJob(cluster.map_service, cluster.nodes, 256, 768, "s3", job_id="b")
    a.start()
    with pytest.raises(ReshardError, match="unfinished move a"):
        b.start()  # while a is running
    a.backfill()
    a.verify()
    a.cutover()
    a.cleanup()
    with pytest.raises(ReshardError, match="plan the move again"):
        b.run()  # after a: the plan is out of date
    assert cluster.nodes["s3"].data == {} and cluster.nodes["s0"].mirrors == [] and cluster.map_service.moves == []
    assert all(router.get(f"k{i}").value == i for i in range(400))


def test_cutover_checks_the_owner_again_and_always_unfreezes(cluster, router):
    """Bug: the cutover read the map right before it published, so it never
    noticed a change since the plan; and a refused publish left the range frozen."""
    job = ready_to_cut_over(cluster)
    current = cluster.shard_map
    cluster.map_service.publish(current.with_move(1000, 1100, "s1"), expected_version=current.version)
    with pytest.raises(ReshardError, match="belong to s1"):
        job.cutover()
    assert job.phase is Phase.VERIFIED and cluster.nodes["s0"].frozen == []


@pytest.mark.parametrize("rolling_back", [False, True])
def test_a_lost_publish_race_changes_nothing(cluster, router, monkeypatch, rolling_back):
    """Bug: StaleMapVersion left all writes to the range failing with ShardFrozen for ever."""
    job = ready_to_cut_over(cluster)
    if rolling_back:
        job.cutover()
    owner = "s2" if rolling_back else "s0"
    real = cluster.map_service.publish

    def somebody_else_is_faster(new_map, expected_version):
        monkeypatch.setattr(cluster.map_service, "publish", real)
        real(cluster.shard_map.with_move(4000, 4096, "s0"), expected_version)
        return real(new_map, expected_version)

    monkeypatch.setattr(cluster.map_service, "publish", somebody_else_is_faster)
    step = job.rollback if rolling_back else job.cutover
    with pytest.raises(StaleMapVersion):
        step()
    key = key_in(0, 1024)
    assert router.put(key, "still writable").value == "still writable" and router.last_hops[-1] == owner
    step()  # the job can go on
    assert router.get(key).value == "still writable"
    assert cluster.shard_map.shard_for(key) == ("s0" if rolling_back else "s2")


def test_target_that_dies_after_the_backfill_does_not_get_the_range(cluster, router):
    """Bug: checksums ignored ``down``, so the map was switched to a dead shard."""
    job = ready_to_cut_over(cluster)
    cluster.nodes["s2"].down = True
    with pytest.raises(ShardUnavailable):
        job.cutover()
    assert cluster.shard_map.version == 1 and cluster.nodes["s0"].frozen == []
    assert router.put(key_in(0, 1024), "ok").value == "ok"


def test_failed_run_is_rolled_back(cluster, router):
    """Bug: a move that failed half way left its mirror on; the copy on the target went on filling up."""
    cluster.nodes["s2"].down = True
    job = ReshardJob(cluster.map_service, cluster.nodes, 0, 1024, "s2")
    with pytest.raises(ShardUnavailable):
        job.run()
    cluster.nodes["s2"].down = False
    router.put(key_in(0, 1024), "x")
    assert job.phase is Phase.ROLLED_BACK and cluster.nodes["s0"].mirrors == [] and cluster.nodes["s2"].data == {}


# -- the moment of the cutover ------------------------------------------------------------


def test_old_owner_stops_serving_before_the_new_one_starts(cluster, router):
    """Bug: shards learn a map one after another. If the target was told first,
    it accepted a write while the source still answered reads with the old value."""
    key = key_in(0, 1024)
    job = ready_to_cut_over(cluster)
    seen = []

    def between_the_shards(shard_map):
        with pytest.raises(WrongShard):
            cluster.nodes["s0"].get(key)
        seen.append(shard_map.version)

    cluster.map_service._listeners.insert(0, between_the_shards)
    job.cutover()
    assert seen == [2] and router.get(key).value is not None


def test_first_write_on_the_new_owner_is_mirrored_back(cluster, router):
    """Bug: the reverse mirror was added after the publish. A write in between
    was missing on the source and the rollback was refused for good."""
    key = key_in(0, 1024)
    job = ready_to_cut_over(cluster)
    cluster.map_service.subscribe(lambda m: m.version == 2 and router.put(key, "right after the publish"))
    job.cutover()
    job.rollback()
    assert router.get(key).value == "right after the publish" and router.last_hops == ["s2", "map", "s0"]


def test_rollback_repairs_a_source_that_missed_a_mirrored_write(cluster, router):
    """Bug: one mirrored write lost while the source was down made the rollback impossible."""
    key = key_in(0, 1024)
    job = ready_to_cut_over(cluster)
    job.cutover()
    cluster.nodes["s0"].down = True
    router.put(key, "only on s2")
    with pytest.raises(ShardUnavailable):
        job.rollback()
    assert router.put(key, "s2 still takes writes").version == 3
    cluster.nodes["s0"].down = False
    job.rollback()
    assert router.get(key).value == "s2 still takes writes" and cluster.shard_map.shard_for(key) == "s0"


def test_router_with_an_old_map_finds_a_range_that_left_a_dead_shard(cluster, router):
    """Bug: the old owner was down, so it could not answer WrongShard, and the
    router went on asking it although the range had long moved."""
    key = key_in(0, 1024)
    ready_to_cut_over(cluster).cutover()
    cluster.nodes["s0"].down = True
    assert router.get(key).value is not None and router.last_hops == ["s0", "map", "s2"]
    with pytest.raises(RequestFailed):
        router.get(key_in(1024, 2048))  # still owned by the dead shard: one look at the map, then fail


def test_router_waits_for_a_shard_that_has_not_seen_its_new_map(cluster):
    """Bug: the router burned its three redirects in microseconds and answered 502."""
    key = key_in(0, 1024)
    late = cluster.nodes["s2"]
    cluster.map_service._listeners.remove(late.on_map)

    class Clock(VirtualClock):
        def sleep(self, seconds):
            super().sleep(seconds)
            late.on_map(cluster.shard_map)  # the map arrives while the router waits

    waiting = cluster.router(clock=Clock())
    ready_to_cut_over(cluster).cutover()
    assert waiting.get(key).value is not None and waiting.last_hops == ["s0", "map", "s2", "map", "s2"]


def test_an_older_map_never_replaces_a_newer_one(cluster):
    """Bug: two publishes at the same time could reach a node as v3, then v2;
    it stayed on v2 and served slots it no longer owned."""
    v2 = cluster.shard_map.with_move(0, 4096, "s0")
    v3 = v2.with_move(0, 4096, "s1")
    node = cluster.nodes["s0"]
    node.on_map(v3)
    node.on_map(v2)
    assert node.map_version == 3 and node.owned == []


def test_tombstone_missed_by_the_target_is_repaired(cluster, router):
    """Bug: checksums skipped tombstones. A key written and deleted while the
    target was down started again at version 1 there, and everything that
    compares versions (rollback, global index) took the new value for an old one."""
    key = key_in(0, 1024, "new")
    job = ReshardJob(cluster.map_service, cluster.nodes, 0, 1024, "s2")
    job.start()
    job.backfill()
    cluster.nodes["s2"].down = True
    router.put(key, 1)
    router.delete(key)
    cluster.nodes["s2"].down = False
    assert job.verify().repaired_slots == [slot_of(key)]
    job.cutover()
    assert router.put(key, "again").version == 3


# -- locks -------------------------------------------------------------------------------


def test_mirrored_write_holds_no_lock_on_the_source(cluster, router, monkeypatch):
    """Bug: the copy was sent while the source was locked. Two moves in opposite
    directions then waited for each other's lock, and both shards hung."""
    ready_to_cut_over(cluster)
    key = key_in(0, 1024)
    target, answered = cluster.nodes["s2"], []
    real = target.apply

    def apply(k, record):
        other = threading.Thread(target=lambda: answered.append(router.get(key).value), daemon=True)
        other.start()
        other.join(5)  # with the bug: blocked until the write is over
        answered.append("copied")
        return real(k, record)

    monkeypatch.setattr(target, "apply", apply)
    router.put(key, "new")
    assert answered == ["new", "copied"]


def test_freeze_waits_for_copies_that_are_on_their_way(cluster, router, monkeypatch):
    """A write whose copy has not arrived yet must not slip behind the final checksum."""
    ready_to_cut_over(cluster)
    source, target = cluster.nodes["s0"], cluster.nodes["s2"]
    frozen, freezers = threading.Event(), []
    real = target.apply

    def apply(k, record):
        freezers.append(threading.Thread(target=lambda: (source.freeze(0, 1024), frozen.set()), daemon=True))
        freezers[0].start()
        assert not frozen.wait(0.05)
        return real(k, record)

    monkeypatch.setattr(target, "apply", apply)
    router.put(key_in(0, 1024), "new")
    assert frozen.wait(5)


def test_write_between_plan_and_switch_is_not_lost(monkeypatch):
    """Bug: the Rebalancer planned first and switched the store afterwards. A key
    written in between sat on its old shard, was in no plan, and could not be
    read any more after finish()."""
    ring = ConsistentHashRing(["a", "b"])
    bigger = ring.copy()
    bigger.add_node("c")
    store = ShardedKeyValueStore(ring)
    key = next(f"n{i}" for i in range(999) if bigger.shard_for(f"n{i}") == "c")
    import sharding.rebalancing as module
    real = module.plan_moves

    def plan_while_a_client_writes(*args):
        plan = real(*args)
        store.put(key, "acknowledged")
        return plan

    monkeypatch.setattr(module, "plan_moves", plan_while_a_client_writes)
    Rebalancer(store, bigger).finish()
    assert store.get(key) == "acknowledged"


# -- indexes and fan-out ---------------------------------------------------------------------


def test_first_write_on_a_new_shard_reaches_the_global_index(cluster, router):
    """Bug: a new shard published no change events until the indexer's next
    round. A write before that never reached the global index, and the lag said 0."""
    index = GlobalIndex("email", cluster.shard_map)
    indexer = GlobalIndexer({"s0": cluster.nodes["s0"], "s1": cluster.nodes["s1"]}, index)
    indexer.nodes = cluster.nodes
    ReshardJob(cluster.map_service, cluster.nodes, 0, 1024, "s2").run()
    key = key_in(0, 1024)
    router.put(key, {"email": "new@x"})
    assert indexer.pending() == 1 and indexer.drain() == 1
    assert [k for k, _ in find_by_global_index(router, index, "new@x")["rows"]] == [key]


def test_value_that_cannot_be_indexed_is_stored_whole(cluster, router):
    """Bug: a list in an indexed field raised in the middle of the write. The row
    was stored, but without index entry, change event, mirror copy or answer."""
    index = GlobalIndex("email", cluster.shard_map)
    indexer = GlobalIndexer(cluster.nodes, index)
    router.put("user:1", {"email": "a@x"})
    assert router.put("user:1", {"email": ["a@x", "b@x"]}).version == 2
    assert router.put("user:1", {"email": None}).version == 3
    router.put("user:1", {"email": "c@x"})
    indexer.drain()
    for lookup in (lambda t: [k for k, _ in find_by_local_index(cluster.nodes, cluster.shard_map, "email", t).rows],
                   index.lookup):
        assert (lookup("a@x"), lookup(None), lookup("c@x")) == ([], [], ["user:1"])


def test_applied_events_are_dropped_from_the_outbox(cluster, router):
    """Bug: every event stayed in memory for the life of the server."""
    indexer = GlobalIndexer(cluster.nodes, GlobalIndex("email", cluster.shard_map))
    for i in range(50):
        router.put(f"k{i}", {"email": f"{i}@x"})
    assert indexer.drain(max_events=20) == 20 and indexer.pending() == 30
    assert indexer.drain() == 30 and indexer.pending() == 0
    assert sum(len(n.outbox) for n in cluster.nodes.values()) == 0
    router.put("k1", {"email": "again@x"})
    assert indexer.drain() == 1 and indexer.index.lookup("again@x") == ["k1"]


def test_shard_added_while_the_lag_is_counted(cluster, monkeypatch):
    """Bug: "dictionary changed size during iteration" ended the drain thread for good."""
    indexer = GlobalIndexer(cluster.nodes, GlobalIndex("email", cluster.shard_map))
    node = cluster.nodes["s0"]
    real = node.changes_written

    def a_split_adds_a_shard():
        cluster.add_node(f"s{len(cluster.nodes)}")
        return real()

    monkeypatch.setattr(node, "changes_written", a_split_adds_a_shard)
    assert indexer.pending() == 0


def test_fan_out_with_an_old_map_is_never_silently_incomplete(cluster, router):
    """Bug: with a map from before a cutover, the old owner left the moved rows
    out, the new owner was not asked, and the result said ``partial: false``."""
    for i in range(200):
        router.put(f"u{i}", {"email": "same@x"})
    old_map = cluster.shard_map
    ReshardJob(cluster.map_service, cluster.nodes, 0, 1024, "s2").run()
    stale = find_by_local_index(cluster.nodes, old_map, "email", "same@x")
    assert stale.partial and stale.missing == ["s0", "s1"] == stale.shards_stale
    clock = VirtualClock()
    fresh = find_by_local_index(cluster.nodes, old_map, "email", "same@x", refresh=lambda: cluster.shard_map,
                                clock=clock)
    assert not fresh.partial and len(fresh.rows) == 200 and clock.now() > 0


def test_transact_checks_co_location_on_a_fresh_map(cluster, router):
    """Bug: co-location was checked once, on the cached map. Keys that a move had
    parted ended as ``too_many_redirects``; keys it had brought together were refused."""
    a, b = key_in(0, 1024), key_in(1024, 2048)
    parted = cluster.router(clock=VirtualClock())
    ready_to_cut_over(cluster).cutover()
    with pytest.raises(CrossShard):
        parted.transact([a, b], lambda v: v, "t1")
    c = key_in(2048, 4096)
    current = cluster.shard_map
    together = cluster.router(clock=VirtualClock())
    cluster.map_service.publish(current.with_move(1024, 2048, "s1"), expected_version=current.version)
    assert set(together.transact([b, c], lambda v: {k: 1 for k in v}, "t2")) == {b, c}


def test_phase_lines_carry_the_callers_request_id(cluster, caplog):
    """Bug: the job's own id was logged as ``request_id``, so the operator's id found nothing."""
    with caplog.at_level("INFO", logger="sharding"):
        ReshardJob(cluster.map_service, cluster.nodes, 0, 10, "s2", job_id="split-1", request_id="op-7").run()
    lines = [json.loads(r.getMessage()) for r in caplog.records]
    assert {(line["request_id"], line["job_id"]) for line in lines} == {("op-7", "split-1")} and len(lines) == 6
