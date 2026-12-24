"""Seeded traffic on a virtual clock, ground truth, and the load simulation.

:func:`run_traffic` drives one fleet with readers and writers and lets several
checkers watch the same fleet. That is possible because a checker changes
nothing: it only reads, and a miss stays a miss.

:class:`Audit` is the answer key. It looks inside the fleet, which no checker
can do, and says which findings are false alarms and which wrong entries
nobody reported.

:func:`load_simulation` is part 1 of ``make load-test``: 70 minutes with a slow
replica and the five bugs one after the other, watched at four sampling rates.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import contextlib
import itertools
import random
from collections.abc import Callable
from dataclasses import dataclass
from typing import Any

from cachecheck.checker import MINUTE, CheckerConfig, ConsistencyChecker
from cachecheck.clock import FakeClock
from cachecheck.model import Unreachable
from cachecheck.system import BUGS, Fleet

#: The cause the trace must name for each planted bug.
CAUSE_OF = {"lost_delete": "lost_delete", "stale_fill": "stale_fill", "wrong_compare": "wrong_compare",
            "skip_new_replica": "replica_skipped", "torn_fill": "torn_fill"}


@dataclass(frozen=True)
class Load:
    """How much traffic, on how many keys."""

    keys: int = 5_000
    writes_per_s: float = 10
    reads_per_s: float = 60
    zipf_s: float = 0.9
    row_deletes: float = 0.02  # share of writes that delete the row
    think_ms: float = 500  # a writer first reads the item, thinks up to this long, then saves


def warm(fleet: Fleet, load: Load, rng: random.Random, share: float = 0.6) -> None:
    """Rows with a history (versions 1 to 120), and ``share`` of them in every cache."""
    for i in range(load.keys):
        fleet.load(f"item-{i:05d}", rng.randint(1, 120), f"start-{i}")
        for replica in fleet.replicas():
            if rng.random() < share:
                fleet.read(f"item-{i:05d}", replica, fill_ms=0)


def run_traffic(fleet: Fleet, clock: FakeClock, load: Load, rng: random.Random, start_ms: float, end_ms: float,
                every_second: Callable[[float], None]) -> None:
    """Send reads and writes from ``start_ms`` to ``end_ms``; heartbeat and ``every_second`` once a second."""
    span = end_ms - start_ms
    names = [f"item-{i:05d}" for i in range(load.keys)]
    weights = list(itertools.accumulate((rank + 1) ** -load.zipf_s for rank in range(load.keys)))
    popular = names[:]
    rng.shuffle(popular)
    operations: list[tuple[float, str, str]] = []
    for key in rng.choices(popular, cum_weights=weights, k=int(load.reads_per_s * span / 1000)):
        operations.append((start_ms + rng.random() * span, "read", key))
    for _ in range(int(load.writes_per_s * span / 1000)):
        at, key = start_ms + rng.random() * span, rng.choice(names)
        kind = "delete" if rng.random() < load.row_deletes else "write"
        operations += [(max(start_ms, at - rng.random() * load.think_ms), "read", key), (at, kind, key)]
    operations.sort()
    done = 0
    for second in range(int(start_ms // 1000) + 1, int(end_ms // 1000) + 1):
        while done < len(operations) and operations[done][0] <= second * 1000:
            at, kind, key = operations[done]
            done += 1
            clock.set(at)
            if kind == "read":
                with contextlib.suppress(Unreachable):  # the client goes to the database instead
                    fleet.read(key, rng.choice(fleet.replicas()))
            else:
                fleet.write(key, None if kind == "delete" else f"value-{at:.3f}")
        clock.set(second * 1000)
        fleet.heartbeat()
        every_second(second * 1000)


class Audit:
    """Compares one checker with the truth at the first reporting age."""

    def __init__(self, fleet: Fleet, checker: ConsistencyChecker) -> None:
        """``checker`` must check every key, or its unsampled keys all count as missed."""
        self._fleet = fleet
        self._checker = checker
        self._next = 0  # stream offset of the next write to judge
        self._seen = 0  # findings judged so far
        self.true_findings = 0
        self.false_alarms = 0
        self.missed = 0

    def step(self, now: float) -> None:
        """Call right after the checker's tick, so that both look at the same moment."""
        findings = self._checker.findings
        new = itertools.islice(reversed(findings.values()), len(findings) - self._seen)
        self._seen = len(findings)
        for finding in new:
            if self._fleet.is_wrong(finding.replica, finding.key):
                self.true_findings += 1
            else:
                self.false_alarms += 1
        age = self._checker.config.report_ages_ms[0]
        for event in self._fleet.read_stream(self._next, 1_000):
            if event.commit_ms + age > now:
                return
            self._next = event.offset + 1
            # Only the newest write of a key: an older one has nothing left to be right about.
            if event.key is None or self._fleet.read_database(event.key).version != event.version:
                continue
            self.missed += sum(self._fleet.is_wrong(name, event.key) and (event.offset, name) not in findings
                               for name in self._fleet.replicas())


def seconds(ms: float | None) -> float | None:
    """Milliseconds as seconds with one decimal, for the tables."""
    return None if ms is None else round(ms / 1000, 1)


def age_rows(checker: ConsistencyChecker) -> list[dict[str, Any]]:
    """The checker's report by age, with the age in minutes."""
    return [{"age_min": a["age_ms"] / MINUTE, "samples": a["consistent"] + a["wrong"], "wrong": a["wrong"],
             "unknown": a["unknown"], "nines": a["nines"], "bound": a["bound"]} for a in checker.report()["ages"]]


#: What happens when, in minutes: ten quiet minutes with two slow spells, then ten for each bug.
PHASE_MIN = 10
SLOW_SPELLS = ((3, 5, 20_000), (6, 7, 90_000))  # from, to, mean lag of r2 in ms


def load_simulation(load: Load = Load(), rates: tuple[float, ...] = (1.0, 0.25, 0.05, 0.01),
                    seed: int = 11) -> dict[str, Any]:
    """70 minutes, one fleet, one checker per sampling rate."""
    rng = random.Random(seed)
    clock = FakeClock(0)
    fleet = Fleet(clock, seed=seed)
    warm(fleet, load, rng)
    everything = 10 * PHASE_MIN * MINUTE  # one window for the whole run
    checkers = [ConsistencyChecker(fleet, clock, CheckerConfig(sample_rate=r, window_ms=everything,
                                                               max_findings=100_000)) for r in rates]
    audit = Audit(fleet, checkers[0])
    starts = {bug: (1 + i) * PHASE_MIN * MINUTE for i, bug in enumerate(BUGS)}

    def every_second(now: float) -> None:
        for begin, end, lag in SLOW_SPELLS:
            if now == begin * MINUTE:
                fleet.lag_ms["r2"] = lag
            elif now == end * MINUTE:
                fleet.lag_ms["r2"] = 100
        for bug, start in starts.items():
            if now == start:
                fleet.plant(bug)
                if bug == "skip_new_replica":
                    fleet.add_replica("r4")
            elif now == start + PHASE_MIN * MINUTE:
                fleet.fix(bug)
        for checker in checkers:
            checker.tick()
        audit.step(now)

    minutes = (len(BUGS) + 2) * PHASE_MIN
    run_traffic(fleet, clock, load, rng, 0, minutes * MINUTE, every_second)

    writes = sum(1 for e in fleet.read_stream(0, 10 ** 9) if e.key is not None)
    rows = []
    for rate, checker in zip(rates, checkers):
        found = {}
        for bug, start in starts.items():
            hits = [f for f in checker.findings.values() if f.cause == CAUSE_OF[bug]]
            found[bug] = {"findings": len(hits),
                          "first_suspect_s": seconds(min((f.first_suspect_ms for f in hits), default=start) - start)
                          if hits else None,
                          "reported_s": seconds(min(f.reported_ms for f in hits) - start) if hits else None}
        late_only = [f for f in checker.findings.values() if f.cause == "delivery_late"]
        rows.append({"sample_rate": rate, "bugs_found": sum(1 for v in found.values() if v["findings"]),
                     "found": found, "suspects": checker.stats["suspects"], "ages": age_rows(checker),
                     "late_reported": len(late_only),
                     "late_cleared_by_5_min": sum(1 for f in late_only if f.wrong_at_ms == [MINUTE]),
                     "cache_reads": checker.stats["cache_reads"],
                     "cache_reads_per_s": round(checker.stats["cache_reads"] / (minutes * 60), 2),
                     "database_reads": checker.stats["database_reads"],
                     "naive_database_reads": checker.stats["events_sampled"]})
    return {"workload": {"minutes": minutes, "keys": load.keys, "writes": writes, "writes_per_s": load.writes_per_s,
                         "reads_per_s": load.reads_per_s, "replicas": 3, "slow_spells_min": SLOW_SPELLS,
                         "bug_starts_min": {bug: start / MINUTE for bug, start in starts.items()}},
            "checkers": rows,
            "audit": {"true_findings": audit.true_findings, "false_alarms": audit.false_alarms,
                      "missed": audit.missed},
            "trace": {"offered": fleet.tracer.offered, "kept": fleet.tracer.kept}}
