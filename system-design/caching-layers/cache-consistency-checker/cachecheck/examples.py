"""The five worked examples and the failure timeline, as plain data.

Every function is deterministic. ``make golden`` writes the results to
``tests/regression/golden/``, and the README and the images take their numbers
from there.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import random
from dataclasses import replace
from typing import Any

from cachecheck.checker import MINUTE, CheckerConfig, ConsistencyChecker, judge, nines
from cachecheck.clock import FakeClock
from cachecheck.model import Answer, Event, digest_of
from cachecheck.simulation import CAUSE_OF, Audit, Load, age_rows, run_traffic, seconds, warm
from cachecheck.system import BUGS, Fleet


# ---------------------------------------------------------------------------
# 1. The core check
# ---------------------------------------------------------------------------
def core_check() -> dict[str, Any]:
    """One event, every answer a replica can give, and one round over a real fleet."""
    event = Event(offset=17, key="x", version=4, digest=digest_of("price 12"), commit_ms=0)
    answers = [
        ("version 4, same value", Answer("hit", 4, digest_of("price 12"), True)),
        ("version 3", Answer("hit", 3, digest_of("price 10"), True)),
        ("version 5", Answer("hit", 5, digest_of("price 15"), True)),
        ("miss", Answer("miss", None, None, True)),
        ("version 4, another value", Answer("hit", 4, digest_of("price 10"), True)),
        ("cached 'not found'", Answer("not_found", None, None, True)),
    ]
    table = [{"answer": name, "by_value": judge(event, a), "by_version_only": judge(event, a, "version")}
             for name, a in answers]

    # The same check on a fleet: r2 will lose the delete, r3 never held the key.
    clock = FakeClock(0)
    fleet = Fleet(clock, lost_one_in=1)
    fleet.plant("lost_delete", "r2")
    fleet.load("x", 3, "price 10")
    for name in ("r1", "r2"):
        fleet.read("x", name, fill_ms=0)
    clock.set(1_000)
    fleet.write("x", "price 12")
    clock.set(1_010)  # before any delete has arrived
    before = _ask_all(fleet, "x")
    clock.set(20_000)
    after = _ask_all(fleet, "x")
    fleet.read("x", "r1", fill_ms=0)
    fleet.write("x", "price 15")
    clock.set(40_000)
    fleet.read("x", "r1", fill_ms=0)
    newer = _ask_all(fleet, "x", version=4)
    return {"event": {"key": "x", "version": 4}, "verdicts": table,
            "fleet": [{"when": "10 ms after the write", "replicas": before},
                      {"when": "19 s after the write", "replicas": after},
                      {"when": "39 s after, r1 has loaded version 5", "replicas": newer}]}


def _ask_all(fleet: Fleet, key: str, version: int | None = None) -> list[dict[str, Any]]:
    """Ask every replica about the newest write of ``key``, or about the one that made ``version``."""
    event = next(e for e in reversed(fleet.read_stream(0, 100)) if e.key == key and version in (None, e.version))
    out = []
    for name in fleet.replicas():
        answer = fleet.get(name, key, event.offset)
        out.append({"replica": name, "state": answer.state, "version": answer.version,
                    "processed": answer.processed, "verdict": judge(event, answer)})
    return out


# ---------------------------------------------------------------------------
# 2. Slow or wrong
# ---------------------------------------------------------------------------
def slow_vs_wrong() -> dict[str, Any]:
    """One write, four replicas: healthy, 40 s late, 3 min late, and one that loses the delete."""
    clock = FakeClock(0)
    fleet = Fleet(clock, ("healthy", "late-40s", "late-3min", "lost"), lost_one_in=1)
    fleet.lag_ms.update({"late-40s": 40_000, "late-3min": 180_000})
    fleet.plant("lost_delete", "lost")
    fleet.load("x", 3, "old")
    for name in fleet.replicas():
        fleet.read("x", name, fill_ms=0)
    clock.set(1_000)
    fleet.write("x", "new")
    looks: dict[str, list[dict[str, Any]]] = {name: [] for name in fleet.replicas()}

    class Recorder:
        """Passes every call on to the fleet and writes down the answers to the checker."""

        replicas, read_stream, read_database, trace = (fleet.replicas, fleet.read_stream, fleet.read_database,
                                                       fleet.trace)

        def get(self, replica: str, key: str, offset: int) -> Answer:
            """One look."""
            answer = fleet.get(replica, key, offset)
            looks[replica].append({"age_s": seconds(clock.now_ms() - 1_000), "version": answer.version,
                                   "state": answer.state, "processed": answer.processed})
            return answer

    checker = ConsistencyChecker(Recorder(), clock)
    for second in range(2, 11 * 60):
        clock.set(second * 1_000)
        fleet.heartbeat()
        checker.tick()
    findings = {f["replica"]: f for f in checker.findings_view()}
    rows = []
    for name in fleet.replicas():
        finding = findings.get(name)
        rows.append({"replica": name, "looks": looks[name],
                     "wrong_at_min": [age / MINUTE for age in finding["wrong_at_ms"]] if finding else [],
                     "kind": finding["kind"] if finding else None, "cause": finding["cause"] if finding else None,
                     "cleared_s": seconds(finding["cleared_ms"] - 1_000) if finding and finding["cleared_ms"]
                     else None})
    return {"ages": age_rows(checker),
            "look_ages_s": [seconds(a) for a in checker._look_ages], "replicas": rows}


# ---------------------------------------------------------------------------
# 3. Checking cheaply
# ---------------------------------------------------------------------------
def cheap_checks() -> dict[str, Any]:
    """The same ten minutes watched by three checkers that ask the database at different moments."""
    modes = ("always", "on_suspect", "at_age")
    fleet, checkers, _ = _watched("lost_delete", minutes=10, slow_replica=True,
                                  configs=[CheckerConfig(ask_database=mode) for mode in modes])
    writes = checkers[0].stats["events_sampled"]
    rows = [{"ask_database": mode, "database_reads": c.stats["database_reads"],
             "per_1000_writes": round(1000 * c.stats["database_reads"] / writes, 1),
             "cache_reads": c.stats["cache_reads"], "suspects": c.stats["suspects"], "findings": len(c.findings)}
            for mode, c in zip(modes, checkers)]

    # Why the database is needed at all: a cached "not found" carries no version.
    clock = FakeClock(0)
    small = Fleet(clock, lost_one_in=1)
    checker = ConsistencyChecker(small, clock)
    for key in ("gone", "back"):
        small.write(key, "a")
        small.write(key, None)
    clock.set(1_000)
    for key in ("gone", "back"):
        small.read(key, "r1", fill_ms=0)  # r1 now caches "not found" for both, and that is right
    small.plant("lost_delete", "r1")
    small.write("back", "b")  # the row exists again, and r1 loses the news
    for second in range(2, 90):
        clock.set(second * 1_000)
        small.heartbeat()
        checker.tick()
    return {"writes": writes, "modes": rows, "wrong_entries_at_the_end": len(fleet.wrong_entries()),
            "not_found": {"suspects": checker.stats["suspects"], "database_reads": checker.stats["database_reads"],
                          "superseded": sum(n for (age, _, result), n in checker.totals.items()
                                            if result == "superseded" and age == MINUTE),
                          "findings": [{"key": f["key"], "replica": f["replica"], "seen": f["seen"],
                                        "expected_version": f["expected_version"]}
                                       for f in checker.findings_view()]}}


# ---------------------------------------------------------------------------
# 4 and 5. Planted bugs, and their causes
# ---------------------------------------------------------------------------
def _watched(bug: str | None, minutes: int, configs: list[CheckerConfig], slow_replica: bool = False,
             trace_window_ms: float = 10_000, seed: int = 3) -> tuple[Fleet, list[ConsistencyChecker], Audit]:
    """Traffic for ``minutes`` with one bug planted, then quiet until every sample is closed."""
    rng = random.Random(seed)
    clock = FakeClock(0)
    fleet = Fleet(clock, seed=seed, trace_window_ms=trace_window_ms)
    load = Load()
    warm(fleet, load, rng)
    if bug is not None:
        fleet.plant(bug)
    if bug == "skip_new_replica":
        fleet.add_replica("r4")
    if slow_replica:
        fleet.lag_ms["r3"] = 15_000  # late at the first look, in time for the first reporting age
    long_window = 100 * MINUTE  # one figure for the whole run
    checkers = [ConsistencyChecker(fleet, clock, replace(c, window_ms=long_window, max_findings=100_000))
                for c in configs]
    audit = Audit(fleet, checkers[-1])

    def every_second(now: float) -> None:
        for checker in checkers:
            checker.tick()
        audit.step(now)

    run_traffic(fleet, clock, load, rng, 0, minutes * MINUTE, every_second)
    run_traffic(fleet, clock, replace(load, writes_per_s=0, reads_per_s=0), rng, minutes * MINUTE,
                (minutes + 11) * MINUTE, every_second)
    return fleet, checkers, audit


def planted_bugs() -> dict[str, Any]:
    """Each bug for ten minutes: found or not, how soon, and the nines at each age."""
    rows = []
    for bug in (None, *BUGS):
        configs = [CheckerConfig(first_look_ms=0), CheckerConfig(compare="version"), CheckerConfig()]
        fleet, (at_once, by_version, checker), audit = _watched(bug, 10, configs)
        findings = list(checker.findings.values())
        first = min(findings, key=lambda f: f.reported_ms, default=None)
        rows.append({
            "bug": bug or "none", "writes": checker.stats["events_sampled"], "findings": len(findings),
            "missed": audit.missed, "false_alarms": audit.false_alarms, "ages": age_rows(checker),
            "first_bad_write_s": seconds(first.commit_ms) if first else None,
            "suspect_after_s": seconds(first.first_suspect_ms - first.commit_ms) if first else None,
            "reported_after_s": seconds(first.reported_ms - first.commit_ms) if first else None,
            "kinds": {kind: sum(f.kind == kind for f in findings) for kind in ("late", "lost")},
            "findings_when_looking_at_once": len(at_once.findings),
            "findings_by_version_only": len(by_version.findings)})
    return {"runs": rows, "proof": [{"samples": n, "nines": nines(n, 0)[0]} for n in
                                    (1_000, 30_000, 1_000_000, 30_000_000_000)]}


def finding_cause() -> dict[str, Any]:
    """The trace names the bug behind each finding, and how much log that takes."""
    rows = []
    for bug in BUGS:
        fleet, (checker,), _ = _watched(bug, 5, [CheckerConfig()])
        causes: dict[str, int] = {}
        for finding in checker.findings.values():
            causes[finding.cause] = causes.get(finding.cause, 0) + 1
        rows.append({"bug": bug, "expected": CAUSE_OF[bug], "findings": len(checker.findings), "causes": causes})
    # One finding, line by line.
    fleet, (checker,), _ = _watched("stale_fill", 1, [CheckerConfig()])
    finding = next(iter(checker.findings.values()))
    story = [{"after_ms": round(r["at_ms"] - finding.commit_ms, 1), **{k: r[k] for k in ("where", "action", "version")}}
             for r in fleet.trace(finding.key) if r["where"] in ("database", "relay", finding.replica)
             and r["at_ms"] >= finding.commit_ms]
    # A window shorter than the slowest fill cuts off the line that matters.
    _, (short,), _ = _watched("stale_fill", 5, [CheckerConfig()], trace_window_ms=300)
    cut: dict[str, int] = {}
    for f in short.findings.values():
        cut[f.cause] = cut.get(f.cause, 0) + 1
    return {"runs": rows, "story": {"key": finding.key, "replica": finding.replica, "version": finding.expected_version,
                                    "seen": finding.seen, "cause": finding.cause, "records": story},
            "short_window": {"window_ms": 300, "causes": dict(sorted(cut.items()))}, "volume": _log_volume()}


def _log_volume() -> dict[str, Any]:
    """Five minutes of a read-heavy cache that is too small for its keys: what a full log would hold."""
    rng = random.Random(5)
    clock = FakeClock(0)
    load = Load(keys=20_000, writes_per_s=1, reads_per_s=450)
    fleet = Fleet(clock, capacity=5_000, seed=5)
    run_traffic(fleet, clock, load, rng, 0, 5 * MINUTE, lambda now: None)
    tracer = fleet.tracer
    return {"reads_per_write": 450, "records_if_everything_is_logged": tracer.offered, "records_kept": tracer.kept,
            "share_kept": round(tracer.kept / tracer.offered, 4)}


# ---------------------------------------------------------------------------
# The failure timeline: the checker itself is in trouble
# ---------------------------------------------------------------------------
def blind_checker() -> dict[str, Any]:
    """Five times the checker itself is in trouble, minute by minute.

    In the two stream runs a bug is planted while the stream is away, which is
    the worst moment: a monitor that only counts wrong answers stays green.
    """
    return {name: _blind_run(name) for name in ("stream_lost", "stream_trimmed", "overload", "overload_shedding",
                                                "replica_silent")}


def _blind_run(name: str) -> dict[str, Any]:
    rng = random.Random(8)
    clock = FakeClock(0)
    fleet = Fleet(clock, seed=8, lost_one_in=10, retention=600 if name == "stream_trimmed" else 100_000)
    load = Load(keys=2_000, writes_per_s=2, reads_per_s=4)
    warm(fleet, load, rng)
    overload = name.startswith("overload")
    limits = {"looks_per_tick": 12, "shed_overdue": name == "overload_shedding"} if overload else {}
    checker = ConsistencyChecker(fleet, clock, CheckerConfig(window_ms=5 * MINUTE, alert_age_ms=MINUTE,
                                                             objective=0.99, **limits))
    rows = []

    def every_second(now: float) -> None:
        checker.tick()
        if now % MINUTE == 0:
            report = checker.report()
            age = report["ages"][0]
            rows.append({"minute": int(now // MINUTE), "state": report["state"], "doubts": report["doubts"],
                         "delay_s": seconds(report["delay_ms"]), "nines_at_1_min": age["nines"],
                         "unknown_at_1_min": age["unknown"], "wrong_at_1_min": age["wrong"],
                         "naive_state": "inconsistent" if age["wrong"] else "ok"})

    def phase(until_min: int, writes_per_s: float = load.writes_per_s) -> None:
        run_traffic(fleet, clock, replace(load, writes_per_s=writes_per_s), rng, clock.now_ms(), until_min * MINUTE,
                    every_second)

    phase(4)
    if name.startswith("stream"):
        fleet.stream.connected = False
        fleet.plant("lost_delete")
        phase(10)
        fleet.stream.connected = True
        fleet.fix("lost_delete")
    elif overload:
        phase(6, writes_per_s=20)
    else:
        fleet.set_reachable("r2", False)
        phase(10)
        fleet.set_reachable("r2", True)
    phase(20)
    reported = {(f.replica, f.key) for f in checker.findings.values()}
    wrong = fleet.wrong_entries()
    return {"minutes": rows, "events_missed": checker.stats["events_missed"], "findings": len(checker.findings),
            "wrong_entries_at_the_end": len(wrong), "never_reported": sum(entry not in reported for entry in wrong),
            "samples_shed": checker.stats["samples_shed"],
            "breaker_skips": checker.stats["breaker_skips"]}
