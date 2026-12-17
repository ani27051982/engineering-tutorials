"""Unit tests for partitioning: stable keys, per-user ordering, consumer groups and fencing.

Author: Animesh Kumar Dubey
"""

import pytest

from notifications.partitioning import (
    ConsumerGroup,
    KeyedQueue,
    StaleGeneration,
    partition_for,
    partitions_needed,
    skew_report,
    stable_hash,
)

pytestmark = pytest.mark.unit


def test_partition_is_stable_and_in_range():
    assert stable_hash("user-42") == stable_hash("user-42")
    assert all(0 <= partition_for(f"u{i}", 64) < 64 for i in range(1_000))
    assert partition_for("u7", 64) == partition_for("u7", 64)
    with pytest.raises(ValueError):
        partition_for("u7", 0)


def test_users_spread_evenly_but_tenants_do_not():
    by_user = skew_report((f"user{i}" for i in range(100_000)), 64)
    assert by_user["max_over_mean"] < 1.1 and by_user["empty_partitions"] == 0
    # The same 100,000 messages keyed by tenant: 3 tenants, one of them sending 90%.
    tenants = ["big"] * 90_000 + ["mid"] * 9_000 + ["small"] * 1_000
    by_tenant = skew_report(tenants, 64)
    assert by_tenant["max"] == 90_000 and by_tenant["empty_partitions"] >= 61


def test_keyed_queue_keeps_one_users_messages_in_order_and_one_at_a_time():
    q = KeyedQueue()
    q.push("ana", "shipped", 0)
    q.push("ana", "delivered", 0)
    q.push("bo", "welcome", 0)
    key, item = q.pop(0)
    assert (key, item) == ("ana", "shipped")
    # ana's second message waits while the first is in flight; bo's is free to go.
    assert q.pop(0) == ("bo", "welcome")
    assert q.pop(0) is None
    q.ack("ana")
    assert q.pop(0) == ("ana", "delivered")


def test_retry_blocks_only_that_user_and_keeps_its_place():
    q = KeyedQueue()
    q.push("ana", "shipped", 0)
    q.push("ana", "delivered", 0)
    q.push("bo", "welcome", 1)
    q.pop(0)
    q.retry("ana", 5_000)  # back-off: "shipped" comes back at 5 s, still before "delivered"
    assert q.pop(10) == ("bo", "welcome")
    assert q.pop(4_999) is None
    assert q.next_ready_at() == 5_000
    assert q.pop(5_000) == ("ana", "shipped")


def test_unordered_queue_lets_a_later_message_overtake_a_retry():
    q = KeyedQueue(ordered=False)
    q.push("ana", "shipped", 0)
    q.push("ana", "delivered", 0)
    key, _ = q.pop(0)
    q.retry(key, 5_000)
    assert q.pop(0)[1] == "delivered"  # the anomaly per-user ordering prevents


def test_release_puts_the_head_back_unchanged_and_len_counts_items():
    q = KeyedQueue()
    q.push("ana", "a", 3)
    q.push("ana", "b", 3)
    q.pop(3)
    q.release("ana")
    assert len(q) == 2 and q.blocked_keys() == 0
    assert q.pop(3) == ("ana", "a")


def test_sticky_rebalance_moves_fewer_partitions_than_range():
    sticky = ConsumerGroup(64)
    sticky.rebalance(["w0", "w1", "w2", "w3"])
    grow = sticky.rebalance(["w0", "w1", "w2", "w3", "w4"])
    ranged = ConsumerGroup(64)
    ranged.rebalance(["w0", "w1", "w2", "w3"], "range")
    grow_range = ranged.rebalance(["w0", "w1", "w2", "w3", "w4"], "range")
    assert grow["moved"] == 12  # the minimum: the new worker's fair share
    assert grow_range["moved"] > 2 * grow["moved"]
    assert grow["max_load"] - grow["min_load"] <= 1
    owned_by_w2 = len(sticky.partitions_of("w2"))
    shrink = sticky.rebalance(["w0", "w1", "w3", "w4"])
    assert shrink["moved"] == owned_by_w2  # only the leaving worker's partitions move


def test_losing_a_worker_moves_only_its_partitions():
    g = ConsumerGroup(16)
    g.rebalance(["a", "b", "c", "d"])
    before = {p: g.lease(p).worker for p in range(16)}
    g.rebalance(["a", "b", "d"])
    moved = [p for p in range(16) if g.lease(p).worker != before[p]]
    assert all(before[p] == "c" for p in moved) and len(moved) == 4


def test_zombie_with_an_old_generation_is_fenced():
    g = ConsumerGroup(8)
    g.rebalance(["a", "b"])
    old = g.lease(0)
    g.check(old)
    g.rebalance(["a", "b", "c"])
    with pytest.raises(StaleGeneration):
        g.check(old)
    g.check(g.lease(0))


def test_partitions_needed_rounds_up_to_a_power_of_two():
    assert partitions_needed(30_000, 1_000) == 64
    assert partitions_needed(10, 1_000) == 1
