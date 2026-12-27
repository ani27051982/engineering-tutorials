"""The processing queue: at-least-once delivery with leases, retries with jitter and a dead-letter queue.

It behaves like a hosted queue (SQS-style visibility timeouts):

* ``receive`` hands a visible job to a worker and hides it for
  ``visibility_ms`` (a *lease*) with a fresh **receipt**.
* ``ack`` with that receipt deletes the job. A worker that crashed never
  acks, so the lease expires and another worker gets the job again: work
  must be idempotent (variant keys are content-addressed, so writing them
  twice is harmless).
* An ack with an **old receipt** (a slow worker whose lease already expired
  and was handed to someone else) is refused, so it cannot delete the
  second worker's lease.
* ``fail`` schedules a retry after an exponential backoff with **full
  jitter** (``random(0, min(cap, base x 2^attempt))``), so a thousand jobs
  that failed together on one bad dependency do not retry together.
  Permanent errors (a corrupt file) skip the retries.
* After ``max_attempts`` a job goes to the **dead-letter queue** with its
  last error, for a human or a repair job. A job that *kills* its worker
  never reaches ``fail``, so ``receive`` counts too: when the lease of the
  last attempt runs out, the job is dead-lettered instead of handed out
  again (``on_dead`` tells the owner of the queue).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import itertools
import random
import threading
from dataclasses import dataclass, field

from photofeed.clock import Clock


@dataclass
class Job:
    """One unit of work."""

    job_id: str
    kind: str
    payload: dict
    attempts: int = 0
    visible_at: int = 0
    receipt: str = ""
    errors: list[str] = field(default_factory=list)


class JobQueue:
    """In-memory queue with leases, receipts, jittered retries and a DLQ. Thread-safe."""

    def __init__(self, clock: Clock, name: str = "media", visibility_ms: int = 30_000, max_attempts: int = 4,
                 base_backoff_ms: int = 1_000, max_backoff_ms: int = 60_000, seed: int = 7) -> None:
        """Create an empty queue."""
        self.clock = clock
        self.name = name
        self.visibility_ms = visibility_ms
        self.max_attempts = max_attempts
        self.base_backoff_ms = base_backoff_ms
        self.max_backoff_ms = max_backoff_ms
        self._rng = random.Random(seed)
        self._jobs: dict[str, Job] = {}
        self._dedupe: dict[str, str] = {}
        self.dead: list[Job] = []
        self.on_dead = None  # called with a job that receive() dead-lettered (its last lease ran out)
        self._ids = itertools.count(1)
        self._receipts = itertools.count(1)
        self._lock = threading.Lock()
        self.stats = {"enqueued": 0, "deduped": 0, "received": 0, "redelivered": 0, "acked": 0,
                      "stale_acks": 0, "retries": 0, "dead_lettered": 0}

    def put(self, kind: str, payload: dict, dedupe_key: str | None = None) -> str:
        """Enqueue; the same ``dedupe_key`` while the first job is pending returns the first job."""
        with self._lock:
            if dedupe_key and dedupe_key in self._dedupe and self._dedupe[dedupe_key] in self._jobs:
                self.stats["deduped"] += 1
                return self._dedupe[dedupe_key]
            job_id = f"{self.name}-{next(self._ids):06d}"
            self._jobs[job_id] = Job(job_id, kind, dict(payload), visible_at=self.clock.now_ms())
            if dedupe_key:
                self._dedupe[dedupe_key] = job_id
            self.stats["enqueued"] += 1
            return job_id

    def receive(self) -> Job | None:
        """Lease the oldest visible job (or None). Redelivers jobs whose lease expired, ``max_attempts`` times."""
        now = self.clock.now_ms()
        crashed: list[Job] = []
        with self._lock:
            ready = []
            for j in list(self._jobs.values()):
                if j.visible_at > now:
                    continue
                if j.receipt and j.attempts >= self.max_attempts:  # every worker that took it died
                    del self._jobs[j.job_id]
                    j.errors.append(f"no answer from the worker in {j.attempts} attempts")
                    self.dead.append(j)
                    self.stats["dead_lettered"] += 1
                    crashed.append(j)
                else:
                    ready.append(j)
            out = self._lease(min(ready, key=lambda j: (j.visible_at, j.job_id)), now) if ready else None
        for j in crashed:  # outside the lock: the callback may use the queue
            if self.on_dead is not None:
                self.on_dead(j)
        return out

    def _lease(self, job: Job, now: int) -> Job:
        """Hide ``job`` under a fresh receipt; the caller holds the lock."""
        if job.receipt:
            self.stats["redelivered"] += 1
        job.attempts += 1
        job.receipt = f"r{next(self._receipts)}"
        job.visible_at = now + self.visibility_ms
        self.stats["received"] += 1
        return Job(job.job_id, job.kind, dict(job.payload), job.attempts, job.visible_at, job.receipt,
                   list(job.errors))

    def ack(self, job: Job) -> bool:
        """Delete a job; refused (False) if ``job.receipt`` is not the current lease."""
        with self._lock:
            cur = self._jobs.get(job.job_id)
            if cur is None or cur.receipt != job.receipt:
                self.stats["stale_acks"] += 1
                return False
            del self._jobs[job.job_id]
            self.stats["acked"] += 1
            return True

    def fail(self, job: Job, error: str, permanent: bool = False) -> str:
        """Record a failure: ``"retry"`` (after jittered backoff), ``"dead"`` or ``"stale"``."""
        now = self.clock.now_ms()
        with self._lock:
            cur = self._jobs.get(job.job_id)
            if cur is None or cur.receipt != job.receipt:
                self.stats["stale_acks"] += 1
                return "stale"
            cur.errors.append(error)
            if permanent or cur.attempts >= self.max_attempts:
                del self._jobs[job.job_id]
                self.dead.append(cur)
                self.stats["dead_lettered"] += 1
                return "dead"
            cap = min(self.max_backoff_ms, self.base_backoff_ms * 2 ** (cur.attempts - 1))
            cur.visible_at = now + self._rng.randint(0, cap)  # full jitter
            cur.receipt = ""  # not leased any more; a late ack with the old receipt is refused
            self.stats["retries"] += 1
            return "retry"

    def depth(self) -> int:
        """Jobs waiting or leased (not acked, not dead)."""
        with self._lock:
            return len(self._jobs)

    def next_visible_at(self) -> int | None:
        """When the next job becomes visible (None if the queue is empty)."""
        with self._lock:
            return min((j.visible_at for j in self._jobs.values()), default=None)

    def oldest_age_ms(self) -> int:
        """Age of the oldest pending job, by its visibility time (an SLI: processing backlog)."""
        now = self.clock.now_ms()
        with self._lock:
            return max((now - j.visible_at for j in self._jobs.values() if j.visible_at <= now), default=0)
