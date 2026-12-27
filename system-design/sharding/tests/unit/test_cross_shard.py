"""Unit tests for example 8 (scatter-gather, local and global indexes) and
example 9 (cross-shard transfer as a saga).

Author: Animesh Kumar Dubey
"""

import random

import pytest

from sharding import Cluster, ReshardJob
from sharding.clock import VirtualClock
from sharding.indexes import (
    GlobalIndex,
    GlobalIndexer,
    PartialResult,
    changes_of,
    find_by_global_index,
    find_by_local_index,
    scatter_gather,
)
from sharding.metrics import Registry
from sharding.saga import CoordinatorCrash, SagaLog, TransferSaga, local_transfer

pytestmark = pytest.mark.unit

CITIES = ["Pune", "Delhi", "Mumbai"]


@pytest.fixture
def users():
    cluster = Cluster(["s0", "s1", "s2", "s3"], index_fields=("email", "city"))
    index = GlobalIndex("email", cluster.shard_map)
    indexer = GlobalIndexer(cluster.nodes, index)
    router = cluster.router(clock=VirtualClock())
    for i in range(200):
        router.put(f"user:{i}", {"email": f"u{i}@example.com", "city": CITIES[i % 3]})
    indexer.drain()
    return cluster, router, index, indexer


def test_scatter_gather_returns_every_shards_rows(users):
    cluster, *_ = users
    result = find_by_local_index(cluster.nodes, cluster.shard_map, "city", "Pune", timeout_s=0.05)
    assert not result.partial and len(result.shards_ok) == 4
    assert len(result.rows) == len(range(0, 200, 3))
    assert result.latency_s == pytest.approx(0.001)


def test_slow_shard_times_out_and_result_is_partial_not_late(users):
    cluster, *_ = users
    cluster.nodes["s2"].extra_latency_s = 0.5
    cluster.nodes["s3"].down = True
    metrics = Registry()
    result = find_by_local_index(cluster.nodes, cluster.shard_map, "city", "Pune", timeout_s=0.05, metrics=metrics)
    assert result.partial and result.missing == ["s2", "s3"]
    assert result.shards_timed_out == ["s2"] and result.shards_failed == ["s3"]
    assert result.latency_s == 0.05  # bounded by the timeout, not by the 500 ms shard
    assert 0 < len(result.rows) < len(range(0, 200, 3))
    misses = metrics.get("sharding_scatter_shard_misses_total")
    assert misses.value(reason="timeout") == 1 and misses.value(reason="unavailable") == 1
    with pytest.raises(PartialResult):
        scatter_gather(cluster.nodes, cluster.shard_map, lambda n: n.find("city", "Pune"), 0.05, allow_partial=False)


def test_local_index_is_fresh_global_index_is_eventually_consistent(users):
    cluster, router, index, indexer = users
    router.put("user:7", {"email": "new7@example.com", "city": "Pune"})
    # Local index: updated in the same local write, so it is immediately right.
    local = find_by_local_index(cluster.nodes, cluster.shard_map, "email", "new7@example.com")
    assert [k for k, _ in local.rows] == ["user:7"]
    # Global index: the change event is still in the outbox (the anomaly).
    assert indexer.pending() == 1
    assert find_by_global_index(router, index, "new7@example.com")["rows"] == []
    stale = find_by_global_index(router, index, "u7@example.com")
    assert stale["rows"] == [] and stale["stale_entries"] == 1  # old entry filtered by reading the row
    indexer.drain()
    assert [k for k, _ in find_by_global_index(router, index, "new7@example.com")["rows"]] == ["user:7"]
    assert index.lookup("u7@example.com") == []


def test_global_lookup_touches_one_partition(users):
    _, _, index, _ = users
    assert index.lookup("u5@example.com") == ["user:5"]
    partition = index.partition_for("u5@example.com")
    holders = [p for p, terms in index.partitions.items() if "u5@example.com" in terms]
    assert holders == [partition]


def test_global_index_survives_duplicate_and_reordered_events():
    cluster = Cluster(["s0", "s1", "s2", "s3"])
    GlobalIndexer(cluster.nodes, GlobalIndex("email", cluster.shard_map))  # never drained: the outboxes keep all
    router = cluster.router(clock=VirtualClock())
    for i in range(200):
        router.put(f"user:{i}", {"email": f"u{i}@example.com"})
    for version in range(3):
        router.put("user:1", {"email": f"v{version}@example.com", "city": "Pune"})
    router.delete("user:2")
    events = changes_of(cluster.nodes.values())
    assert len(events) == 204
    fresh = GlobalIndex("email", cluster.shard_map)
    shuffled = events + events[-10:]  # duplicates
    random.Random(5).shuffle(shuffled)  # and any order
    for event in shuffled:
        fresh.apply(event)
    assert fresh.lookup("v2@example.com") == ["user:1"]
    assert fresh.lookup("v0@example.com") == [] and fresh.lookup("u1@example.com") == []
    assert fresh.lookup("u2@example.com") == []
    assert fresh.ignored > 0


def test_scatter_gather_during_a_move_has_no_duplicates(users):
    cluster, *_ = users
    cluster.add_node("s4")
    job = ReshardJob(cluster.map_service, cluster.nodes, 0, 1024, "s4")
    job.start()
    job.backfill()  # s4 holds copies but does not own them yet
    result = find_by_local_index(cluster.nodes, cluster.shard_map, "city", "Pune")
    keys = [k for k, _ in result.rows]
    assert len(keys) == len(set(keys)) == len(range(0, 200, 3))
    assert job.verify().ok
    job.cutover()
    result = find_by_local_index(cluster.nodes, cluster.shard_map, "city", "Pune")
    assert len(result.rows) == len(range(0, 200, 3)) and "s4" in result.shards_ok


# -- sagas -------------------------------------------------------------------------------


@pytest.fixture
def bank():
    cluster = Cluster(["s0", "s1", "s2", "s3"])
    router = cluster.router(clock=VirtualClock())
    names = [f"acct:{i}" for i in range(40)]
    a = names[0]
    b = next(n for n in names if cluster.shard_map.shard_for(n) != cluster.shard_map.shard_for(a))
    router.put(a, 100)
    router.put(b, 50)
    return cluster, router, a, b


def test_saga_commits_across_shards(bank):
    _, router, a, b = bank
    assert TransferSaga(router).transfer("t1", a, b, 30) == "committed"
    assert (router.get(a).value, router.get(b).value) == (70, 80)


def test_saga_aborts_when_funds_are_short(bank):
    _, router, a, b = bank
    assert TransferSaga(router).transfer("t1", a, b, 500) == "aborted"
    assert (router.get(a).value, router.get(b).value) == (100, 50)


def test_saga_compensates_when_credit_fails(bank):
    cluster, router, a, b = bank
    cluster.nodes[cluster.shard_map.shard_for(b)].down = True
    log = SagaLog()
    assert TransferSaga(router, log).transfer("t1", a, b, 30) == "compensated"
    assert router.get(a).value == 100 and router.get(a).version == 3  # debit then refund
    assert log.state("t1") == "compensated"


def test_saga_compensates_when_destination_is_missing(bank):
    _, router, a, _ = bank
    assert TransferSaga(router).transfer("t1", a, "acct:nobody", 30) == "compensated"
    assert router.get(a).value == 100


def test_crashed_coordinator_resumes_without_double_debit(bank):
    _, router, a, b = bank
    log = SagaLog()
    with pytest.raises(CoordinatorCrash):
        TransferSaga(router, log, crash_after="debit").transfer("t1", a, b, 30)
    assert log.state("t1") == "debited" and router.get(a).value == 70
    assert TransferSaga(router, log).resume("t1") == "committed"
    assert (router.get(a).value, router.get(b).value) == (70, 80)  # debit replay was a no-op
    assert TransferSaga(router, log).transfer("t1", a, b, 30) == "committed"  # duplicate request
    assert router.get(b).value == 80


def test_saga_is_not_isolated_readers_see_money_in_flight(bank):
    _, router, a, b = bank
    log = SagaLog()
    with pytest.raises(CoordinatorCrash):
        TransferSaga(router, log, crash_after="debit").transfer("t1", a, b, 30)
    # Between the steps the money is in neither account: the anomaly sagas allow.
    assert router.get(a).value + router.get(b).value == 120
    TransferSaga(router, log).resume("t1")
    assert router.get(a).value + router.get(b).value == 150


def test_co_located_accounts_need_no_saga(bank):
    _, router, _, _ = bank
    router.put("{acme}:wallet", 100)
    router.put("{acme}:escrow", 0)
    out = local_transfer(router, "{acme}:wallet", "{acme}:escrow", 40, op_id="l1")
    assert out["{acme}:escrow"].value == 40 and router.get("{acme}:wallet").value == 60
