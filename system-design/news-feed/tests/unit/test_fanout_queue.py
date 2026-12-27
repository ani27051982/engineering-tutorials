"""Unit tests for the partitioned fan-out queue and its workers.

Author: Animesh Kumar Dubey
"""

import pytest

from newsfeed import FanoutWorker, PartitionedQueue, QueueFull, WorkerCrash

pytestmark = pytest.mark.unit


def task(q, author, n=0, kind="push"):
    return q.new_task(kind, author, n, n, ("f1",), now=n)


def test_tasks_of_one_author_share_a_partition_and_keep_their_order():
    q = PartitionedQueue(partitions=8)
    for n in range(5):
        q.put(task(q, "ana", n))
    p = q.partition_for("ana")
    assert q.depth(p) == 5 and q.depth() == 5
    order = []
    while (t := q.poll(p)) is not None:
        order.append(t.post_id)
        q.ack(p, t.task_id)
    assert order == [0, 1, 2, 3, 4]


def test_one_task_in_flight_per_partition_until_ack():
    q = PartitionedQueue(partitions=1)
    q.put(task(q, "ana", 1))
    q.put(task(q, "ana", 2))
    first = q.poll(0)
    assert q.poll(0) is None  # the second must wait: ordering per partition
    q.ack(0, first.task_id)
    assert q.poll(0).post_id == 2


def test_full_partition_refuses_tasks_back_pressure():
    q = PartitionedQueue(partitions=1, capacity=2)
    assert q.offer(task(q, "ana", 1)) and q.offer(task(q, "ana", 2))
    assert not q.offer(task(q, "ana", 3))
    with pytest.raises(QueueFull):
        q.put(task(q, "ana", 4))
    assert q.stats.rejected == 2 and q.depth() == 2
    q.poll(0)  # in flight still counts toward the bound
    assert not q.offer(task(q, "ana", 5))


def test_crashed_worker_task_is_redelivered_at_the_head():
    q = PartitionedQueue(partitions=1)
    for n in (1, 2):
        q.put(task(q, "ana", n))
    seen = []
    worker = FanoutWorker("w0", q, [0], lambda t: seen.append(t.post_id))
    worker.crash_after = 0
    with pytest.raises(WorkerCrash):
        worker.run_once()
    assert seen == [1] and q.stats.acked == 0  # the work happened, the ack did not
    assert q.redeliver(0) == 1
    assert worker.run_once() and worker.run_once() and not worker.run_once()
    assert seen == [1, 1, 2]  # at-least-once: task 1 ran twice, order kept
    assert q.stats.redelivered == 1 and q.stats.acked == 2 and q.depth() == 0


def test_worker_polls_its_partitions_round_robin():
    q = PartitionedQueue(partitions=4)
    authors = {}
    for name in [f"a{i}" for i in range(40)]:
        authors.setdefault(q.partition_for(name), name)
    for p, name in authors.items():
        q.put(task(q, name, p))
    seen = []
    worker = FanoutWorker("w", q, sorted(authors), lambda t: seen.append(q.partition_for(t.author)))
    while worker.run_once():
        pass
    assert seen == sorted(authors)


def test_oldest_enqueued_at_gives_the_queue_lag():
    q = PartitionedQueue(partitions=2)
    assert q.oldest_enqueued_at() is None
    q.put(q.new_task("push", "ana", 1, 1, ("x",), now=50))
    q.put(q.new_task("push", "bo", 2, 2, ("x",), now=100))
    assert q.oldest_enqueued_at() == 50
    p = q.partition_for("ana")
    q.ack(p, q.poll(p).task_id)
    assert q.oldest_enqueued_at() == 100


def test_worker_passes_over_the_partitions_it_is_told_to_skip():
    q = PartitionedQueue(partitions=2, capacity=5)
    names = {q.partition_for(n): n for n in ("ana", "bo", "cy", "di", "ed", "flo")}
    for author in names.values():
        q.put(task(q, author, 1))
    worker = FanoutWorker("w", q, [0, 1], lambda t: None)
    assert worker.next_task(skip={0})[0] == 1
    assert worker.next_task(skip={0}) is None and q.depth(0) == 1
