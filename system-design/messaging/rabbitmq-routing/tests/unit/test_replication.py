"""Unit tests for the Raft-like quorum queue and the classic mirrored queue model.

Author: Animesh Kumar Dubey
"""

import pytest

from amqp_broker import FakeClock, MirroredQueue, QuorumQueue, Unavailable

pytestmark = pytest.mark.unit


def _elect(q, clock):
    clock.advance(q.election_timeout_ms)
    q.tick()
    clock.advance(1)
    q.tick()


def test_publish_is_confirmed_only_after_a_majority_holds_it():
    clock = FakeClock(0)
    q = QuorumQueue(clock, lag_ms={"B": 100, "C": 100})
    q.publish("m1")
    assert q.confirmed() == []  # only the leader has it
    clock.advance(100)
    q.tick()
    assert q.confirmed() == ["m1"]
    assert q.safe_copies() == 3


def test_one_slow_follower_does_not_hold_up_confirms():
    clock = FakeClock(0)
    q = QuorumQueue(clock, lag_ms={"C": 10_000})
    q.publish("m1")
    assert q.confirmed() == ["m1"]  # leader + B is a majority


def test_leader_crash_elects_an_up_to_date_follower_and_keeps_every_confirmed_message():
    clock = FakeClock(0)
    q = QuorumQueue(clock, lag_ms={"C": 1_000})
    for i in range(20):
        q.publish(f"m{i}")
        clock.advance(5)
        q.tick()
    confirmed = q.confirmed()
    q.crash("A")
    with pytest.raises(Unavailable):
        q.publish("during election")
    _elect(q, clock)
    assert q.leader == "B" and q.term == 2
    assert q.ready_ids() == confirmed


def test_no_majority_means_unavailable_but_nothing_lost():
    clock = FakeClock(0)
    q = QuorumQueue(clock)
    for i in range(5):
        q.publish(f"m{i}")
    q.crash("B")
    q.crash("C")
    assert not q.available()
    with pytest.raises(Unavailable):
        q.publish("x")
    with pytest.raises(Unavailable):
        q.take()
    q.restart("B")
    q.tick()
    assert q.available() and q.ready_ids() == [f"m{i}" for i in range(5)]


def test_restarted_node_keeps_its_log_and_catches_up():
    clock = FakeClock(0)
    q = QuorumQueue(clock)
    q.publish("m0")
    q.crash("C")
    for i in range(1, 4):
        q.publish(f"m{i}")
    assert len(q.logs["C"]) == 1
    q.restart("C")
    q.tick()
    assert q.logs["C"] == q.logs["A"]


def test_take_and_ack_go_through_the_log():
    clock = FakeClock(0)
    q = QuorumQueue(clock)
    for i in range(3):
        q.publish(f"m{i}")
    assert q.take() == "m0" and q.take() == "m1"
    q.ack("m0")
    assert q.ready_ids() == ["m1", "m2"]


def test_deliveries_of_a_dead_leader_are_redelivered_by_the_next():
    clock = FakeClock(0)
    q = QuorumQueue(clock)
    q.publish("m0")
    assert q.take() == "m0"
    q.crash("A")
    _elect(q, clock)
    assert q.take() == "m0"


def test_uncommitted_entry_of_a_dead_leader_is_overwritten_by_the_next():
    clock = FakeClock(0)
    q = QuorumQueue(clock, lag_ms={"B": 1_000, "C": 1_000})
    q.publish("orphan")  # only on A, never committed
    q.crash("A")
    _elect(q, clock)
    q.restart("A")
    q.tick()
    assert "orphan" not in q.ready_ids()  # A's uncommitted entry is overwritten by the new leader
    assert all(e.msg_id != "orphan" for e in q.logs["A"])


def test_entries_from_an_old_term_are_not_committed_by_counting_alone():
    """Raft: an old-term entry on a majority may still be overwritten; an entry of the new term seals it."""
    clock = FakeClock(0)
    q = QuorumQueue(clock, nodes=("A", "B", "C", "D", "E"), lag_ms={"C": 300, "D": 300, "E": 300})
    q.publish("old")  # term 1, on A and B only: 2 of 5
    q.crash("A")
    clock.advance(500)
    q.tick()  # B leads term 2; its first entry reaches the others 300 ms from now, "old" is there already
    assert q.leader == "B" and sum(any(e.msg_id == "old" for e in q.logs[n]) for n in "BCDE") == 4
    q.tick()
    assert q.confirmed() == [] and q.ready_ids() == []  # 4 of 5 hold it, and that is not enough
    clock.advance(300)
    q.tick()
    assert q.confirmed() == ["old"]


def test_vote_rule_must_be_known():
    with pytest.raises(ValueError):
        QuorumQueue(FakeClock(0), vote_rule="loudest")
    with pytest.raises(ValueError):
        MirroredQueue(FakeClock(0), promote="sometimes")


def test_mirrored_queue_confirms_without_a_quorum():
    clock = FakeClock(0)
    q = MirroredQueue(clock)
    q.crash("B")
    q.crash("C")
    q.publish("m0")  # the leader alone holds it, and it is confirmed
    assert q.confirmed() == ["m0"] and q.safe_copies() == 1


def test_mirrored_promotion_waits_for_the_delay_and_prefers_a_synced_mirror():
    clock = FakeClock(0)
    q = MirroredQueue(clock, promote_delay_ms=500)
    for i in range(3):
        q.publish(f"m{i}")
    q.crash("B")
    q.restart("B")  # unsynchronised
    q.crash("A")
    clock.advance(499)
    q.tick()
    assert not q.available()
    clock.advance(1)
    q.tick()
    assert q.leader == "C" and q.ready_ids() == ["m0", "m1", "m2"]
