"""A partitioned, bounded fan-out queue and the workers that drain it.

Example 1 fans a post out inside the publish call. At scale that is not
possible: an author with 50,000 followers means 50,000 cache writes, far
longer than a request may take. So publishing only stores the post and
*enqueues* fan-out tasks; a pool of workers writes the post IDs into
followers' timelines in the background (Twitter's fan-out service, a Kafka
topic in front of consumers, Sidekiq in Mastodon).

Design points, each with a test:

* **Partitions keyed by author.** Every task about one author (push, backfill
  on follow) goes to the same partition, and one worker owns a partition, so
  they are applied in order. A large fan-out is split into tasks of
  ``batch_size`` followers so that it can be retried in pieces.
* **Bounded partitions = back-pressure.** :meth:`PartitionedQueue.offer`
  refuses a task when its partition is full. The caller then has to do
  something else (shed or degrade) instead of letting memory and lag grow
  without limit; :class:`newsfeed.scaled.ScaledFeed` degrades by serving the
  author's posts from the pull path.
* **At-least-once delivery.** A task stays *in flight* until the worker
  acknowledges it. If the worker crashes or the task fails (a cache node does
  not answer), :meth:`PartitionedQueue.redeliver` puts it back at the head of its partition, so it is processed again,
  possibly after some of its writes were already done. Timeline inserts are
  idempotent, so a duplicate delivery is harmless.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import itertools
from collections import deque
from collections.abc import Callable, Collection
from dataclasses import dataclass, field

from newsfeed.timeline_cache import stable_hash


@dataclass(frozen=True)
class FanoutTask:
    """One unit of background work.

    * ``push``: write ``post_id`` into the timelines of ``users``.
    * ``backfill``: ``users[0]`` just followed ``author``; copy the author's recent posts.
    * ``remove``: ``post_id`` was deleted; remove it from the timelines of ``users``.
    """

    task_id: int
    kind: str
    author: str
    post_id: int
    created_at: int  # the post's time (0 for backfill), for freshness lag
    users: tuple[str, ...]
    enqueued_at: int


class QueueFull(Exception):
    """Raised by :meth:`PartitionedQueue.put` when a partition is at capacity."""


@dataclass
class QueueStats:
    """Counts for metrics and tests."""

    enqueued: int = 0
    rejected: int = 0
    delivered: int = 0
    redelivered: int = 0
    acked: int = 0
    by_kind: dict[str, int] = field(default_factory=dict)


class PartitionedQueue:
    """``partitions`` FIFO queues, each holding at most ``capacity`` tasks (queued plus in flight)."""

    def __init__(self, partitions: int = 8, capacity: int = 10_000) -> None:
        """Create the partitions."""
        if partitions < 1 or capacity < 1:
            raise ValueError("partitions and capacity must be at least 1")
        self.partitions = partitions
        self.capacity = capacity
        self._queues: list[deque[FanoutTask]] = [deque() for _ in range(partitions)]
        self._in_flight: list[dict[int, FanoutTask]] = [{} for _ in range(partitions)]
        self._ids = itertools.count(1)
        self.stats = QueueStats()

    def partition_for(self, key: str) -> int:
        """Partition for a routing key (the author): stable across processes."""
        return stable_hash(key) % self.partitions

    def new_task(self, kind: str, author: str, post_id: int, created_at: int,
                 users: tuple[str, ...], now: int) -> FanoutTask:
        """Build a task with the next ID (not yet enqueued)."""
        return FanoutTask(next(self._ids), kind, author, post_id, created_at, users, now)

    def offer(self, task: FanoutTask) -> bool:
        """Enqueue ``task`` on its author's partition; False (and nothing queued) if it is full."""
        p = self.partition_for(task.author)
        if len(self._queues[p]) + len(self._in_flight[p]) >= self.capacity:
            self.stats.rejected += 1
            return False
        self._queues[p].append(task)
        self.stats.enqueued += 1
        self.stats.by_kind[task.kind] = self.stats.by_kind.get(task.kind, 0) + 1
        return True

    def put(self, task: FanoutTask) -> None:
        """Like :meth:`offer` but raises :class:`QueueFull`."""
        if not self.offer(task):
            raise QueueFull(f"partition {self.partition_for(task.author)} is full")

    def poll(self, partition: int) -> FanoutTask | None:
        """Take the head task of ``partition`` (it stays in flight until :meth:`ack`).

        One task in flight per partition at a time, so tasks of one author
        are applied strictly in order, as with one Kafka consumer per partition.
        """
        if self._in_flight[partition] or not self._queues[partition]:
            return None
        task = self._queues[partition].popleft()
        self._in_flight[partition][task.task_id] = task
        self.stats.delivered += 1
        return task

    def ack(self, partition: int, task_id: int) -> None:
        """The task is done; forget it."""
        del self._in_flight[partition][task_id]
        self.stats.acked += 1

    def redeliver(self, partition: int) -> int:
        """Put every in-flight task of ``partition`` back at its head (the worker died). Returns how many."""
        tasks = list(self._in_flight[partition].values())
        self._in_flight[partition].clear()
        for task in reversed(tasks):
            self._queues[partition].appendleft(task)
        self.stats.redelivered += len(tasks)
        return len(tasks)

    def depth(self, partition: int | None = None) -> int:
        """Tasks waiting or in flight, in one partition or in all."""
        parts = range(self.partitions) if partition is None else (partition,)
        return sum(len(self._queues[p]) + len(self._in_flight[p]) for p in parts)

    def oldest_enqueued_at(self) -> int | None:
        """When the oldest waiting task was enqueued (queue lag = now - this), or None if empty."""
        heads = [q[0].enqueued_at for q in self._queues if q]
        heads += [t.enqueued_at for f in self._in_flight for t in f.values()]
        return min(heads) if heads else None

    def head(self, partition: int) -> FanoutTask | None:
        """The next task of ``partition`` without taking it."""
        q = self._queues[partition]
        return q[0] if q else None


class WorkerCrash(Exception):
    """Injected failure: the worker process dies in the middle of a task."""


class FanoutWorker:
    """Drains the partitions it owns, one task at a time, calling ``handler(task)``.

    ``crash_after = n`` injects a failure: the (n+1)-th task from now is
    processed (all its timeline writes happen) but the worker dies *before*
    acknowledging it, the worst moment for at-least-once delivery, because
    the task will be delivered and applied again.
    """

    def __init__(self, name: str, queue: PartitionedQueue, partitions: list[int],
                 handler: Callable[[FanoutTask], None]) -> None:
        """Own ``partitions`` of ``queue``."""
        self.name = name
        self.queue = queue
        self.partitions = list(partitions)
        self.handler = handler
        self.processed = 0
        self.crash_after: int | None = None
        self._next = 0  # round-robin position over owned partitions

    def next_task(self, skip: Collection[int] = ()) -> tuple[int, FanoutTask] | None:
        """Poll the owned partitions (but not those in ``skip``) round robin.

        Returns ``(partition, task)``, or None if there is nothing to do.
        """
        for _ in range(len(self.partitions)):
            p = self.partitions[self._next % len(self.partitions)]
            self._next += 1
            if p in skip:
                continue
            task = self.queue.poll(p)
            if task is not None:
                return p, task
        return None

    def run_task(self, partition: int, task: FanoutTask) -> None:
        """Process one polled task and ack it (or leave it in flight if the worker crashes)."""
        self.handler(task)
        if self.crash_after is not None:
            if self.crash_after == 0:
                self.crash_after = None
                raise WorkerCrash(f"{self.name} crashed after task {task.task_id}, before acknowledging it")
            self.crash_after -= 1
        self.queue.ack(partition, task.task_id)
        self.processed += 1

    def run_once(self) -> bool:
        """Process at most one task; False if there was nothing to do."""
        polled = self.next_task()
        if polled is None:
            return False
        self.run_task(*polled)
        return True
