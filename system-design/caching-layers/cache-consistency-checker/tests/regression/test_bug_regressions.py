"""Named regressions: each test guards against one bug that is easy to put into a consistency checker.

The test name says which bug. Read the docstring before "fixing" a failure.

Author: Animesh Kumar Dubey
"""

import pytest

from cachecheck import (BUGS, Answer, CheckerConfig, ConsistencyChecker, FakeClock, Fleet, Row, Tracer, diagnose, judge,
                        nines)
from cachecheck.model import digest_of, stable_hash
from cachecheck.simulation import CAUSE_OF
from tests.helpers import NEW, NOT_FOUND, OLD, by_age, run, scripted

pytestmark = pytest.mark.regression


def test_versions_compared_as_text_kept_version_9_when_version_10_arrived():
    """Bug: ``"10" > "9"`` is false. The checker itself must compare numbers, or it calls version 9 newer."""
    _, _, checker = scripted(OLD)
    event = checker._client.write("x", 10, "new", 0)
    assert judge(event, Answer("hit", 9, digest_of("old"), True)) == "older"


def test_checking_the_version_alone_calls_an_old_value_under_the_new_version_right():
    """Bug: a fill stored the old value with the new version number, and only versions were compared."""
    torn = Answer("hit", 4, digest_of("old"), True)
    for compare, wrong in (("version", 0), ("value", 1)):
        _, clock, checker = scripted(torn, compare=compare)
        run(checker, clock, 61)
        assert by_age(checker, "wrong")[0] == wrong


def test_a_first_look_at_once_misses_a_fill_that_lands_later():
    """Bug: the checker looked as soon as the event arrived, saw a miss and closed the sample. A
    slow fill then put the old value back. The first look must wait longer than the slowest fill."""
    findings = {}
    for first_look in (0, 5_000):
        clock = FakeClock(0)
        fleet = Fleet(clock)
        checker = ConsistencyChecker(fleet, clock, CheckerConfig(first_look_ms=first_look))
        fleet.plant("stale_fill")
        fleet.load("x", 3, "old")
        fleet.read("x", "r1", fill_ms=3_000)
        clock.set(10)
        fleet.write("x", "new")
        run(checker, clock, 70)
        assert fleet.is_wrong("r1", "x")
        findings[first_look] = len(checker.findings)
    assert findings == {0: 0, 5_000: 1}


def test_a_checker_that_takes_its_replica_list_from_the_relay_never_asks_the_skipped_replica():
    """Bug: the checker and the relay shared one list, so both forgot the replica that a resize
    added. The list must come from the place clients use."""
    found = {}
    for source in ("relay", "discovery"):
        clock = FakeClock(0)
        fleet = Fleet(clock)
        fleet.plant("skip_new_replica")
        fleet.add_replica("r4")
        fleet.load("x", 3, "old")
        fleet.read("x", "r4", fill_ms=0)
        if source == "relay":
            fleet.replicas = lambda fleet=fleet: list(fleet._relay_targets)
        checker = ConsistencyChecker(fleet, clock)
        fleet.write("x", "new")
        run(checker, clock, 61)
        found[source] = [(f.replica, f.cause) for f in checker.findings.values()]
    assert found == {"relay": [], "discovery": [("r4", "replica_skipped")]}


def test_no_wrong_answers_from_a_stopped_checker_were_reported_as_ok():
    """Bug: the state was "ok" whenever the count of wrong samples was 0. A checker that reads
    nothing counts nothing. The delay comes from heartbeats, so it grows when the stream is dead."""
    system, clock, checker = scripted(NEW)
    run(checker, clock, 10)
    system.events = None
    run(checker, clock, 45)
    report = checker.report()
    assert sum(age["wrong"] for age in report["ages"]) == 0
    assert report["state"] == "unknown" and report["ages"][0]["nines"] is None


def test_a_checker_whose_loop_died_still_reports_its_delay():
    """Bug: the delay was computed inside the tick, so a dead loop kept its last good number."""
    _, clock, checker = scripted(NEW)
    run(checker, clock, 10)
    clock.set(500_000)  # nobody calls tick any more
    assert checker.report()["state"] == "unknown" and checker.report()["delay_ms"] == 500_000


def test_an_unreachable_replica_was_counted_as_a_miss_and_so_as_consistent():
    """Bug: a timeout was handled like a cache miss, and a miss is fine."""
    _, clock, checker = scripted(None)
    run(checker, clock, 61)
    assert by_age(checker, "unknown")[0] == 1 and by_age(checker, "consistent")[0] == 0


def test_ages_measured_from_the_first_look_made_a_late_checker_blame_the_cache():
    """Bug: the age of a sample started at its first look. An age is the time since the write."""
    _, clock, checker = scripted(OLD)
    clock.set(50_000)
    checker.tick()
    clock.set(60_000)
    checker.tick()
    assert by_age(checker, "wrong")[0] == 1
    assert next(iter(checker.findings.values())).reported_ms == 60_000


def test_zero_wrong_in_a_small_sample_was_reported_as_one_hundred_percent():
    """Bug: 0 wrong of 3,000 samples was shown as "ten nines". It only shows three."""
    assert nines(3_000, 0) == (3.0, "at least")


def test_a_cached_not_found_of_a_recreated_row_was_a_false_alarm():
    """Bug: "not found" was compared with the newest row, although the answer was right for the
    delete in between. The later write has its own sample, so this one is only superseded."""
    system, clock, checker = scripted(NOT_FOUND)
    system.rows["x"] = Row(6, "again")
    run(checker, clock, 61)
    assert not checker.findings and by_age(checker, "superseded")[0] == 1


def test_a_trace_window_shorter_than_the_slowest_fill_names_the_wrong_cause():
    """Bug: the window closed before the stale fill landed. The line that matters is missing, and
    what is left looks like a delete that was lost."""
    causes = {}
    for window in (1_000, 10_000):
        tracer = Tracer(window_ms=window)
        tracer.open_window("x", 0)
        tracer.record(0, "x", "database", "commit", 4, digest="new")
        tracer.record(0, "x", "relay", "sent", 4, to=["r1"])
        tracer.record(100, "x", "r1", "received", 4)
        tracer.record(2_500, "x", "r1", "set", 3, digest="old")
        causes[window] = diagnose(tracer.records("x"), "r1", 4)
    assert causes == {1_000: "lost_delete", 10_000: "stale_fill"}


def test_sampling_and_digests_must_not_use_pythons_randomised_hash():
    """Bug: ``hash("x")`` differs in every process, so two checkers would follow different keys
    and a digest made by the database would never match."""
    assert stable_hash(0, "item-00001") == 1590538012023902085
    assert digest_of("price 12") == "35fdcc77ec85ce24"


def test_checking_must_not_fill_the_cache_it_checks():
    """Bug: the checker used the application's read path. Its misses filled the cache, and the
    checker changed the thing it measured."""
    clock = FakeClock(0)
    fleet = Fleet(clock)
    checker = ConsistencyChecker(fleet, clock)
    for i in range(20):
        fleet.write(f"k{i}", "v")
    run(checker, clock, 30)
    assert checker.stats["cache_reads"] == 60
    assert all(fleet.get(name, f"k{i}", 0).state == "miss" for name in fleet.replicas() for i in range(20))


def test_every_planted_bug_is_found_without_a_false_alarm_and_named(golden):
    """The promise of the lesson, read from the golden files so that nobody weakens it by accident."""
    runs = {r["bug"]: r for r in golden("planted_bugs")["runs"]}
    assert set(runs) == {"none", *BUGS} and runs["none"]["findings"] == 0
    for bug in BUGS:
        assert runs[bug]["findings"] > 0 and runs[bug]["reported_after_s"] < 62
        assert runs[bug]["missed"] == runs[bug]["false_alarms"] == 0
    for r in golden("finding_cause")["runs"]:
        assert r["causes"] == {CAUSE_OF[r["bug"]]: r["findings"]}


def test_every_blind_minute_of_the_failure_timeline_is_unknown_or_proven_wrong(golden):
    """While the checker is behind or a replica is silent, no minute may read "ok"."""
    for name, story in golden("blind_checker").items():
        for minute in story["minutes"]:
            if minute["doubts"]:
                assert minute["state"] != "ok" and minute["nines_at_1_min"] is None, (name, minute)
        assert any(m["state"] == "unknown" and m["naive_state"] == "ok" for m in story["minutes"]), name
        assert (story["minutes"][-1]["state"] == "ok") == (name != "overload"), name
