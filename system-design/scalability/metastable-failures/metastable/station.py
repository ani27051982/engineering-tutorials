"""A place where work waits and is done: some workers, one waiting line, and rules for both.

The shop, the price service and the database are three stations. What goes wrong in this lesson goes wrong
here: a worker is just as busy with work that nobody waits for any more.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import math
from collections import deque
from collections.abc import Callable
from dataclasses import dataclass, field

from metastable.loop import Loop

NEVER = float("inf")


class Job:
    """One piece of work: how long it takes, until when it is any use, and whom to tell."""

    __slots__ = ("came", "cost", "deadline", "done", "dropped", "began", "event", "begins")

    def __init__(self, cost: float, done: Callable[[Job], None], dropped: Callable[[Job], None],
                 deadline: float = NEVER, begins: Callable[[], None] | None = None) -> None:
        """``dropped`` is called instead of ``done`` when the station throws the job away."""
        self.begins = begins
        self.cost = cost
        self.deadline = deadline
        self.done = done
        self.dropped = dropped
        self.came = self.began = 0.0
        self.event: list | None = None


@dataclass
class StationStats:
    """What a station has counted since it was made."""

    done: int = 0
    busy: float = 0.0  # seconds of work that were done, over all workers
    peak_running: int = 0


@dataclass
class Rules:
    """How a station treats what waits."""

    cap: float = NEVER  #: how many may wait
    newest_first: bool = False
    drop_expired: bool = False  #: look at the deadline before starting
    slow_from: float = 0.0  #: if above 0: at this many waiting jobs, work takes twice as long
    slowest: float = 1.0  #: and never more than this many times


@dataclass
class Station:
    """``workers`` jobs at a time, the rest in one line."""

    loop: Loop
    name: str
    workers: int
    rules: Rules = field(default_factory=Rules)

    def __post_init__(self) -> None:
        self.stats = StationStats()
        self.waiting: deque[Job] = deque()
        self.running: dict[Job, None] = {}  # a dict, because a set has no order and a simulation needs one
        self.away = 0  # workers that a fault has taken
        self.slow = 1.0  # a fault that makes every job longer

    # -- coming in ---------------------------------------------------------------------------------------
    def submit(self, job: Job) -> bool:
        """Take a job. False if the line is full; then neither ``done`` nor ``dropped`` is ever called."""
        job.came = self.loop.now
        if len(self.running) < self.workers - self.away and not self.waiting:
            self._start(job)
            return True
        if len(self.waiting) >= self.rules.cap:
            if not self.rules.newest_first or not self.waiting:
                return False
            # The oldest is the one that nobody will wait for much longer.
            oldest = self.waiting.popleft()
            oldest.dropped(oldest)
        self.waiting.append(job)
        return True

    def _takes(self, job: Job) -> float:
        """How long this job takes if it begins now, with this line behind it."""
        cost = job.cost * self.slow
        if self.rules.slow_from:
            cost *= min(self.rules.slowest, 1 + len(self.waiting) / self.rules.slow_from)
        return cost

    def _start(self, job: Job) -> None:
        cost = self._takes(job)
        job.began = self.loop.now
        self.running[job] = None
        self.stats.peak_running = max(self.stats.peak_running, len(self.running))
        job.event = self.loop.after(cost, self._end, job)
        if job.begins is not None:
            job.begins()

    def _end(self, job: Job) -> None:
        del self.running[job]
        self.stats.done += 1
        self.stats.busy += self.loop.now - job.began
        self.fill()
        job.done(job)

    def fill(self) -> None:
        """Give waiting jobs to free workers."""
        rules, waiting = self.rules, self.waiting
        while waiting and len(self.running) < self.workers - self.away:
            job = waiting.pop() if rules.newest_first else waiting.popleft()
            # Work that would end too late is as useless as work that is late already.
            if rules.drop_expired and self.loop.now + self._takes(job) > job.deadline:
                job.dropped(job)
            else:
                self._start(job)

    # -- faults and levers ---------------------------------------------------------------------------------
    def take_workers(self, share: float) -> None:
        """A fault: this share of the workers does nothing until it is called with 0. Running jobs finish.

        There is no half worker, so the number is rounded up: half of five queries at a time are three, and half of one
        worker is that one. Otherwise a small station would not feel a small fault at all.
        """
        self.away = math.ceil(self.workers * share - 1e-9)
        self.fill()

    def empty(self) -> int:
        """Throw away everything that waits; returns how much. What runs goes on."""
        thrown, self.waiting = self.waiting, deque()
        for job in thrown:
            job.dropped(job)
        return len(thrown)

    def kill(self) -> None:
        """The process dies: nothing that runs or waits is finished. Whoever asked sees a broken connection."""
        lost = [*self.running, *self.waiting]
        for job in self.running:
            self.loop.cancel(job.event)
        self.running = {}
        self.waiting = deque()
        for job in lost:
            job.dropped(job)
