"""The guard: it looks once a second, warns while the shop is fragile, and carries out the recovery when it is stuck.

It is never on the way of a request. If it dies, the services keep the last limits they were given. The
recovery is a list of steps, and each round does at most one of them:

    cut         let in less than the hidden capacity, checkouts first
    no_retries  one attempt for each page until all is over
    empty       throw away what waits; nobody waits for it any more
    warm        load the most popular products, slowly
    raise       let in a little more, as long as it goes well; fall back if it does not
    watch       everybody is back, look for a while
    lift        take the limits away

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import threading
from collections import deque
from collections.abc import Callable
from dataclasses import dataclass, replace

from metastable.levers import Fleet, Levers, StaleTerm, Unreachable
from metastable.settings import Settings
from metastable.store import Notebook, Recovery
from metastable.watching import GOOD_ENOUGH, Judge, Reading, reading

REASONS = {"no_retries": "one attempt for each page", "empty": "nobody waits for it any more", "warm": "the popular products first"}


@dataclass(frozen=True)
class Plan:
    """The numbers of the recovery. Example 9 shows what happens with others."""

    patience: int = 5  #: rounds in a row that must say "stuck" before anything is done
    cut_to: float = 0.6  #: let in this share of the hidden capacity
    warm_to: float = 0.6  #: go on when the cache could answer this share of the questions
    warm_share: float = 0.6  #: the share of the database that warming may use
    popular: int = 300  #: how many products to load
    longest_warm: float = 60.0  #: go on after this many seconds in any case
    raise_by: float = 0.1  #: how much more to let in each time, as a share of what the price workers can do
    raise_every: float = 3.0  #: and how often
    watch: float = 10.0
    empty_first: bool = False  #: empty the lines before the retries are off; example 9 shows why not
    rest: float = 60.0  #: seconds after a recovery, or after a person has moved a lever, in which no new one begins
    lease: float = 5.0


class Guard:
    """One guard process. Two of them may run; the notebook decides who acts."""

    def __init__(self, name: str, settings: Settings, fleet: Fleet, notebook: Notebook, now: Callable[[], float],
                 plan: Plan = Plan(), reloads: float = 1.0) -> None:
        """``now`` is the clock. ``reloads`` is explained in :class:`~metastable.watching.Judge`."""
        self.name, self.settings, self.fleet, self.notebook, self.now = name, settings, fleet, notebook, now
        self.plan = plan
        self.judge = Judge(settings, reloads)
        self.lock = threading.RLock()  #: a round and an operator's order must not run at the same time
        self.on = True  #: operators can switch the acting off; the guard goes on looking
        self.state = "quiet"
        self.seen_stuck = 0
        self.log: deque[dict[str, object]] = deque(maxlen=1_000)  #: the last steps; a bad week must not fill the memory
        self._before: tuple[float, dict] | None = None
        self._placed = 0  # the term in which this guard has last put the levers

    # -- looking ------------------------------------------------------------------------------------------
    def round(self) -> str:
        """One look and at most one step. Returns the state of the shop, or ``blind``."""
        with self.lock:
            return self._try_round()

    def _try_round(self) -> str:
        try:
            self._round()
        except Unreachable:
            # What it had seen before is no proof any more: stuck for five rounds means five in a row.
            self.state, self._before, self._placed, self.seen_stuck = "blind", None, 0, 0
        except StaleTerm:
            self._placed = 0  # somebody else is in charge by now
        return self.state

    def _round(self) -> None:
        now, counters = self.now(), self.fleet.read()
        before, self._before = self._before, (now, counters)
        term = self.notebook.lead(self.name, now, self.plan.lease)
        if before is None or now <= before[0]:
            return
        look = reading(before[1], counters, now, now - before[0])
        self.state = self.judge.look(look)
        self.seen_stuck = self.seen_stuck + 1 if self.state == "stuck" else 0
        if term is None or not self.on:
            return
        recovery = self.notebook.recovery
        if recovery.step != "idle":
            self._go_on(term, recovery, look)
        elif self.seen_stuck >= self.plan.patience and self._has_rested(recovery, now):
            self.begin(term, f"stuck for {self.seen_stuck} rounds")

    def _has_rested(self, last: Recovery, now: float) -> bool:
        """The rest is read from the notebook, so that a second guard keeps it as well. No reason: there was nothing yet."""
        return not last.reason or now - last.since >= self.plan.rest

    def _write(self, term: int, recovery: Recovery) -> bool:
        if not self.notebook.write(term, recovery):
            return False
        self.log.append({"at": round(self.now(), 3), "guard": self.name, "step": recovery.step,
                         "limit": recovery.limit, "reason": recovery.reason})
        return True

    # -- the recovery -------------------------------------------------------------------------------------
    def begin(self, term: int, reason: str) -> bool:
        """Start the recovery now. Also what the operator's button does."""
        now, limit = self.now(), max(1.0, round(self.plan.cut_to * self.judge.capacity().hidden, 1))
        recovery = Recovery("cut", now, now, limit, limit, 0, reason)
        if not self._write(term, recovery):
            return False
        self._put(term, recovery)
        return True

    def leave_it_to(self, term: int, name: str) -> bool:
        """A person has moved a lever. The recovery ends here, or the guard would move it back. True if there was one."""
        running, now = self.notebook.recovery.step != "idle", self.now()
        return self._write(term, Recovery("idle", now, now, reason=f"levers moved by {name}")) and running

    def _put(self, term: int, recovery: Recovery) -> None:
        """Do what belongs to a step. Doing it twice is harmless, so a new guard may simply do it again."""
        step = recovery.step
        self._placed = 0
        # After a fall the retries stay off. They had been off, and the first round would let all of them out again.
        first = ("cut", "empty") if self.plan.empty_first else ("cut",)
        retries = step == "idle" or (step in first and recovery.falls == 0)
        self.fleet.apply(term, Levers(recovery.limit, retries))
        if step == "empty":
            self.fleet.empty(term)
        self._placed = term

    def _step(self, term: int, recovery: Recovery, step: str, reason: str, **changes: object) -> None:
        after = replace(recovery, step=step, since=self.now(), reason=reason, **changes)
        # First the notebook, then the shop. The other way round, a guard that dies in between leaves a
        # change that nobody knows about.
        if self._write(term, after):
            self._put(term, after)

    def _go_on(self, term: int, recovery: Recovery, look: Reading) -> None:
        plan, now = self.plan, self.now()
        in_step = now - recovery.since
        if self._placed != term:
            # Another guard, or this one before a failure, wrote this step. Whether it was done nobody knows.
            self._put(term, recovery)
        match recovery.step:
            case "cut" | "no_retries" | "empty" as step:
                after = {"cut": "empty", "empty": "no_retries", "no_retries": "warm"} if plan.empty_first else {
                    "cut": "no_retries", "no_retries": "empty", "empty": "warm"}
                self._step(term, recovery, after[step], REASONS[after[step]])
            case "warm":
                if look.warm >= plan.warm_to or in_step >= plan.longest_warm:
                    self._step(term, recovery, "raise", f"the cache could answer {look.warm:.0%}")
                else:
                    self._warm(term, plan.warm_share)
            case "raise":
                self._raise(term, recovery, look, in_step)
            case "watch":
                if not self._goes_well(in_step):
                    self._fall_back(term, recovery)
                elif in_step >= plan.watch:
                    self._step(term, recovery, "lift", "well for long enough", limit=None)
            case "lift":
                self._step(term, recovery, "idle", f"over after {now - recovery.began:.0f} s", limit=None)

    def _warm(self, term: int, share: float) -> None:
        if self.plan.popular:
            self.fleet.warm(term, self.plan.popular, max(1, int(share * self.settings.db_limit)))

    def _goes_well(self, in_step: float) -> bool:
        """Judged over the last three rounds of this step: with two pages a second, one bad page is not a trend."""
        rounds = [r for r in list(self.judge.last)[-3:] if r.at > self.now() - max(in_step, 1.0)]
        good, bad = sum(r.good for r in rounds), sum(r.bad for r in rounds)
        return bad <= 1 or good >= GOOD_ENOUGH * (good + bad)

    def _raise(self, term: int, recovery: Recovery, look: Reading, in_step: float) -> None:
        if not self._goes_well(in_step):
            self._fall_back(term, recovery)
            return
        self._warm(term, 0.0)  # one query at a time from here on: the customers need the rest
        if in_step < self.plan.raise_every:
            return
        limit = recovery.limit
        if look.offered <= limit * 0.9:
            self._step(term, recovery, "watch", "everybody is back")
            return
        more = round(limit + self.plan.raise_by * self.judge.prices(), 1)
        self._step(term, recovery, "raise", "it goes well", limit=more)

    def _fall_back(self, term: int, recovery: Recovery) -> None:
        self._step(term, recovery, "cut", "too much, back to the start", limit=recovery.base, falls=recovery.falls + 1)
