"""Example 5: a priority queue, retries with exponential back-off, and a dead letter queue.

**Priority queue with delays.** Every delivery is a job with a priority and a
``ready_at`` time (now, the end of quiet hours, or the next retry). Jobs live
in two heaps:

* *delayed*, ordered by ``ready_at``: jobs that may not run yet;
* *ready*, ordered by ``(priority, ready_at, seq)``: jobs that may run now.

``pop_ready(now)`` first moves every delayed job whose time has come into the
ready heap, then pops the most urgent. A single heap keyed by ``ready_at``
would serve an old marketing email before a login code that became ready a
millisecond later; a single heap keyed by priority would run a retry before
its back-off had passed. ``seq`` keeps jobs of equal priority and time in
FIFO order, and keeps the heap from ever comparing two job objects.

**Retries with exponential back-off.** A transient provider failure is
retried after ``base * multiplier ** (attempt - 1)``, capped at ``max_delay``:
1 s, 2 s, 4 s, 8 s... Growing delays give a struggling provider room to
recover instead of hammering it at a fixed rate. Optional *jitter* (a seeded
random +/- percentage) spreads out retries of many jobs that failed at the
same moment, so they do not all come back at once.

**Dead letter queue.** After ``max_attempts`` failures, or at once on a
permanent error, the job is parked in the DLQ with its error history instead
of being retried forever or silently dropped. Operators inspect it and can
*redrive* a job once the cause is fixed.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import heapq
import itertools
import random
import threading
from dataclasses import dataclass, field

from notifications.channels import Message, Priority


@dataclass
class DeliveryJob:
    """One message on one channel, plus its retry state."""

    job_id: str
    message: Message
    priority: Priority
    ready_at: int
    category: str = ""
    attempts: int = 0
    errors: list[dict] = field(default_factory=list)

    def as_dict(self) -> dict:
        """JSON-friendly form."""
        return {
            "job_id": self.job_id,
            "notification_id": self.message.notification_id,
            "channel": self.message.channel.value,
            "priority": self.priority.name.lower(),
            "category": self.category,
            "ready_at": self.ready_at,
            "attempts": self.attempts,
            "errors": list(self.errors),
        }


class DeliveryQueue:
    """Ready jobs by priority, delayed jobs by time. Thread-safe."""

    def __init__(self) -> None:
        """Start empty."""
        self._seq = itertools.count()
        self._delayed: list[tuple[int, int, DeliveryJob]] = []
        self._ready: list[tuple[int, int, int, DeliveryJob]] = []
        self._lock = threading.Lock()

    def push(self, job: DeliveryJob) -> None:
        """Add a job; it becomes eligible at ``job.ready_at``."""
        with self._lock:
            heapq.heappush(self._delayed, (job.ready_at, next(self._seq), job))

    def pop_ready(self, now: int) -> DeliveryJob | None:
        """The most urgent job whose time has come, or None."""
        with self._lock:
            while self._delayed and self._delayed[0][0] <= now:
                ready_at, seq, job = heapq.heappop(self._delayed)
                heapq.heappush(self._ready, (int(job.priority), ready_at, seq, job))
            if not self._ready:
                return None
            return heapq.heappop(self._ready)[-1]

    def next_ready_at(self) -> int | None:
        """Earliest time any job can run (ready jobs count as "already")."""
        with self._lock:
            times = [t[1] for t in self._ready[:1]] + [t[0] for t in self._delayed[:1]]
            return min(times) if times else None

    def __len__(self) -> int:
        with self._lock:
            return len(self._ready) + len(self._delayed)


class RetryPolicy:
    """How long to wait before retry number ``attempt`` (1 = first retry), and when to give up."""

    def __init__(
        self,
        max_attempts: int = 4,
        base_delay_ms: int = 1_000,
        multiplier: int = 2,
        max_delay_ms: int = 60_000,
        jitter_percent: int = 0,
        seed: int = 0,
    ) -> None:
        """``max_attempts`` counts every try, the first one included."""
        if max_attempts < 1 or base_delay_ms < 1 or multiplier < 1 or max_delay_ms < base_delay_ms:
            raise ValueError("invalid retry policy")
        if not 0 <= jitter_percent < 100:
            raise ValueError("jitter_percent must be in [0, 100)")
        self.max_attempts = max_attempts
        self.base_delay_ms = base_delay_ms
        self.multiplier = multiplier
        self.max_delay_ms = max_delay_ms
        self.jitter_percent = jitter_percent
        self._rng = random.Random(seed)

    def delay_ms(self, attempt: int) -> int:
        """Back-off before retry ``attempt``: exponential, capped, then jittered."""
        if attempt < 1:
            raise ValueError("attempt starts at 1")
        # Cap the exponent before multiplying so attempt 1,000 cannot build a huge integer.
        delay = self.base_delay_ms
        for _ in range(attempt - 1):
            delay *= self.multiplier
            if delay >= self.max_delay_ms:
                delay = self.max_delay_ms
                break
        if self.jitter_percent:
            spread = delay * self.jitter_percent // 100
            delay += self._rng.randint(-spread, spread)
        return delay

    def should_retry(self, attempts_made: int, permanent: bool) -> bool:
        """True if another attempt is allowed after ``attempts_made`` failures."""
        return not permanent and attempts_made < self.max_attempts


class DeadLetterQueue:
    """Jobs that will not be retried automatically, kept for inspection and redrive."""

    def __init__(self) -> None:
        """Start empty."""
        self._jobs: dict[str, DeliveryJob] = {}
        self._lock = threading.Lock()

    def add(self, job: DeliveryJob) -> None:
        """Park a job."""
        with self._lock:
            self._jobs[job.job_id] = job

    def take(self, job_id: str) -> DeliveryJob:
        """Remove and return a job (for redrive); ``KeyError`` if absent."""
        with self._lock:
            return self._jobs.pop(job_id)

    def jobs(self) -> list[DeliveryJob]:
        """Parked jobs in arrival order."""
        with self._lock:
            return list(self._jobs.values())

    def __len__(self) -> int:
        with self._lock:
            return len(self._jobs)
