"""Unit tests for example 5: priority queue, retry back-off and dead letter queue.

Author: Animesh Kumar Dubey
"""

import pytest

from notifications import Channel, DeadLetterQueue, DeliveryJob, DeliveryQueue, Message, Priority, RetryPolicy

pytestmark = pytest.mark.unit


def job(jid, priority=Priority.NORMAL, ready_at=0):
    return DeliveryJob(jid, Message("n", "u", Channel.EMAIL, "a@x", None, "b"), priority, ready_at)


def drain(q, now):
    out = []
    while (j := q.pop_ready(now)) is not None:
        out.append(j.job_id)
    return out


def test_ready_jobs_come_out_by_priority_then_fifo():
    q = DeliveryQueue()
    for jid, prio in [("low", Priority.LOW), ("n1", Priority.NORMAL), ("urgent", Priority.URGENT),
                      ("n2", Priority.NORMAL), ("high", Priority.HIGH)]:
        q.push(job(jid, prio))
    assert drain(q, 0) == ["urgent", "high", "n1", "n2", "low"]
    assert len(q) == 0


def test_delayed_jobs_wait_for_ready_at():
    q = DeliveryQueue()
    q.push(job("later", Priority.URGENT, ready_at=100))
    q.push(job("now", Priority.LOW, ready_at=0))
    assert q.next_ready_at() == 0
    assert drain(q, 50) == ["now"]
    assert q.next_ready_at() == 100
    assert drain(q, 99) == []
    assert drain(q, 100) == ["later"]
    assert q.next_ready_at() is None


def test_equal_priority_older_ready_at_first():
    q = DeliveryQueue()
    q.push(job("b", ready_at=20))
    q.push(job("a", ready_at=10))
    assert drain(q, 30) == ["a", "b"]


def test_exponential_backoff_is_capped():
    policy = RetryPolicy(base_delay_ms=1_000, multiplier=2, max_delay_ms=10_000)
    assert [policy.delay_ms(a) for a in range(1, 7)] == [1_000, 2_000, 4_000, 8_000, 10_000, 10_000]
    assert policy.delay_ms(10_000) == 10_000


def test_jitter_is_seeded_and_bounded():
    a = RetryPolicy(jitter_percent=20, seed=3)
    b = RetryPolicy(jitter_percent=20, seed=3)
    delays = [a.delay_ms(3) for _ in range(50)]
    assert delays == [b.delay_ms(3) for _ in range(50)]
    assert all(3_200 <= d <= 4_800 for d in delays) and len(set(delays)) > 1


def test_should_retry_counts_attempts_and_respects_permanent():
    policy = RetryPolicy(max_attempts=3)
    assert policy.should_retry(1, False) and policy.should_retry(2, False)
    assert not policy.should_retry(3, False)
    assert not policy.should_retry(1, True)


@pytest.mark.parametrize("kwargs", [{"max_attempts": 0}, {"base_delay_ms": 0}, {"max_delay_ms": 10},
                                    {"jitter_percent": 100}, {"multiplier": 0}])
def test_invalid_policies(kwargs):
    with pytest.raises(ValueError):
        RetryPolicy(**kwargs)
    with pytest.raises(ValueError):
        RetryPolicy().delay_ms(0)


def test_dead_letter_queue_keeps_order_and_takes_by_id():
    dlq = DeadLetterQueue()
    dlq.add(job("j1"))
    dlq.add(job("j2"))
    assert [j.job_id for j in dlq.jobs()] == ["j1", "j2"]
    assert dlq.take("j1").job_id == "j1"
    assert len(dlq) == 1
    with pytest.raises(KeyError):
        dlq.take("j1")
