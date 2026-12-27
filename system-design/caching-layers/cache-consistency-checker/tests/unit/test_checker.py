"""Unit tests of the checker on a scripted system: verdicts, ages, unknowns, budget, report.

Author: Animesh Kumar Dubey
"""

import pytest

from cachecheck import (Answer, CheckerConfig, ConsistencyChecker, FakeClock, Row, Unreachable, judge, nines,
                        settle)
from cachecheck.model import digest_of
from tests.helpers import MISS, NEW, NOT_FOUND, OLD, ScriptedSystem, by_age, run, scripted

pytestmark = pytest.mark.unit


# -- pure decisions ---------------------------------------------------------------------
@pytest.mark.parametrize(("answer", "verdict"), [
    (NEW, "ok"), (MISS, "ok"), (OLD, "older"), (NOT_FOUND, "not_found"),
    (Answer("hit", 5, digest_of("newer"), True), "ok"),
    (Answer("hit", 4, digest_of("old"), True), "mismatch"),
])
def test_judge_an_update(answer, verdict):
    event = ScriptedSystem().write("x", 4, "new", 0)
    assert judge(event, answer) == verdict


def test_judge_a_row_delete():
    event = ScriptedSystem().write("x", 4, None, 0)
    assert judge(event, NOT_FOUND) == "ok"
    assert judge(event, MISS) == "ok"
    assert judge(event, OLD) == "older"
    assert judge(event, Answer("hit", 4, digest_of("old"), True)) == "mismatch"


@pytest.mark.parametrize(("answer", "row", "result"), [
    (OLD, Row(4, "new"), "wrong"),
    (OLD, Row(3, "old"), "consistent"),  # the database itself went back, for example after a restore
    (OLD, Row(5, None), "wrong"),
    (NOT_FOUND, Row(5, None), "consistent"),
    (NOT_FOUND, Row(6, "again"), "superseded"),
    (NOT_FOUND, Row(4, "new"), "wrong"),
    (Answer("hit", 4, digest_of("old"), True), Row(4, "new"), "wrong"),
])
def test_settle_with_the_database_row(answer, row, result):
    event = ScriptedSystem().write("x", 4, "new", 0)
    assert settle(event, answer, row) == result


def test_nines_are_measured_or_a_limit_and_round_down():
    assert nines(0, 0) is None
    assert nines(1_000, 1) == (3.0, "measured")
    assert nines(10_000, 15) == (2.82, "measured")
    assert nines(100, 100) == (0.0, "measured")
    assert nines(30_000, 0) == (4.0, "at least")
    assert nines(2, 0) == (0.0, "at least")


# -- one sample through time ---------------------------------------------------------------
def test_a_right_answer_needs_one_cache_read_and_no_database_read():
    system, clock, checker = scripted(NEW, ("r1", "r2"))
    run(checker, clock, 700)
    assert system.gets == [("r1", "x", 0), ("r2", "x", 0)]
    assert by_age(checker, "consistent") == [2, 2, 2]
    assert checker.stats["database_reads"] == 0 and not checker.findings


def test_a_wrong_answer_is_reported_at_every_age_and_asks_the_database_once_per_age():
    system, clock, checker = scripted(OLD)
    run(checker, clock, 59)
    assert checker.stats["suspects"] == 1 and not checker.findings and checker.stats["database_reads"] == 0
    run(checker, clock, 700)
    assert by_age(checker, "wrong") == [1, 1, 1] and checker.stats["database_reads"] == 3
    [finding] = checker.findings_view()
    assert finding["wrong_at_ms"] == [60_000, 300_000, 600_000]
    assert (finding["seen"], finding["kind"], finding["expected_version"]) == ("version 3", "lost", 4)
    assert (finding["first_suspect_ms"], finding["reported_ms"], finding["cleared_ms"]) == (5_000, 60_000, None)
    assert finding["cause"] == "no_trace" and finding["cause_text"]
    assert not checker._heap, "the sample is closed after the last age"


def test_a_late_replica_clears_and_its_finding_says_when():
    system, clock, checker = scripted(Answer("hit", 3, digest_of("old"), False))
    run(checker, clock, 61)
    [finding] = checker.findings_view()
    assert finding["kind"] == "late" and finding["cleared_ms"] is None
    system.answers["r1"] = MISS
    run(checker, clock, 700)
    [finding] = checker.findings_view()
    assert finding["wrong_at_ms"] == [60_000] and finding["cleared_ms"] == 80_000
    assert by_age(checker, "wrong") == [1, 0, 0] and by_age(checker, "consistent") == [0, 1, 1]


def test_the_limit_counts_unknown_samples_as_wrong():
    assert nines(9_995, 0, 5) == (3.09, "at least"), "3 + 5 of 10,000"
    assert nines(9_995, 5, 5) == (3.3, "measured"), "a measured share speaks for the known ones only"


def test_what_a_finding_says_it_saw():
    for answer, text in ((Answer("hit", 4, digest_of("old"), True), "another value at version 4"),
                         (NOT_FOUND, "not found")):
        _, clock, checker = scripted(answer)
        run(checker, clock, 61)
        assert [f["seen"] for f in checker.findings_view()] == [text]


def test_a_suspect_that_a_newer_write_overtook_is_superseded_not_counted_as_right():
    system, clock, checker = scripted(NOT_FOUND)
    system.rows["x"] = Row(6, "again")
    run(checker, clock, 61)
    assert by_age(checker, "superseded") == [1, 1, 1] and by_age(checker, "consistent") == [0, 0, 0]
    assert checker.report()["ages"][0]["nines"] is None


def test_looks_double_and_never_skip_a_reporting_age():
    checker = scripted(OLD, first_look_ms=2_000, recheck_ms=3_000)[2]
    assert checker._look_ages == [2_000, 3_000, 6_000, 12_000, 24_000, 48_000, 60_000, 96_000, 192_000, 300_000,
                                  384_000, 600_000]


# -- unknown is never clean ------------------------------------------------------------------
def test_a_silent_replica_is_unknown_at_every_age_and_gets_one_call_per_look():
    system, clock, checker = scripted(None)
    run(checker, clock, 700)
    assert by_age(checker, "unknown") == [1, 1, 1] and by_age(checker, "consistent") == [0, 0, 0]
    assert checker.stats["unanswered"] == len(system.gets) == 10
    report = checker.report()
    assert "replica_silent:r1" in report["doubts"] and report["state"] == "unknown"


def test_the_breaker_sends_one_call_per_period_to_a_silent_replica():
    system, clock, checker = scripted(None, breaker_ms=10_000)
    for i in range(20):
        system.write(f"k{i}", 1, "v", 0)
    run(checker, clock, 6)
    assert len(system.gets) == 1 and checker.stats["breaker_skips"] == 20
    system.answers["r1"] = MISS
    run(checker, clock, 30)
    assert by_age(checker, "consistent") == [21, 21, 21], "one probe closes the breaker"


def test_the_pause_of_the_breaker_starts_when_the_call_has_failed():
    """Bug: it started before the call, so a timeout of half a second used up half of the pause."""
    system, clock, checker = scripted(None, breaker_ms=1_000)
    system.write("y", 1, "v", 1_100)

    def time_out(replica, key, offset):
        system.gets.append(clock.now_ms())
        clock.advance(500)
        raise Unreachable(replica)

    system.get = time_out
    clock.set(5_000)
    checker.tick()  # x, and the answer is given up at 5.5 s
    clock.set(6_200)
    checker.tick()  # y is due
    assert system.gets == [5_000] and checker.stats["breaker_skips"] == 1


def test_a_silent_database_makes_a_suspect_unknown_not_wrong():
    system, clock, checker = scripted(OLD)
    system.rows["x"] = None
    run(checker, clock, 61)
    assert by_age(checker, "unknown")[0] == 1 and not checker.findings
    system.rows["x"] = Row(4, "new")
    run(checker, clock, 301)
    assert by_age(checker, "wrong")[1] == 1 and len(checker.findings) == 1


def test_an_age_nobody_looked_at_in_time_is_unknown_even_if_the_answer_is_right():
    _, clock, checker = scripted(NEW)
    clock.set(120_000)  # the checker was away for two minutes
    checker.tick()
    assert by_age(checker, "unknown") == [1, 0, 0] and by_age(checker, "consistent") == [0, 1, 1]


def test_a_look_inside_the_grace_still_decides_the_age():
    for late_ms, results in ((66_000, [1, 0, 0]), (66_001, [0, 0, 0])):
        _, clock, checker = scripted(OLD)
        clock.set(late_ms)
        checker.tick()
        assert by_age(checker, "wrong") == results


def test_a_sample_older_than_the_last_age_is_closed_without_a_cache_read():
    system, clock, checker = scripted(OLD)
    clock.set(700_000)
    checker.tick()
    assert by_age(checker, "unknown") == [1, 1, 1] and system.gets == [] and checker.stats["requeues"] == 0


def test_shedding_closes_overdue_samples_but_never_a_suspect():
    system, clock, checker = scripted(OLD, shed_overdue=True)
    run(checker, clock, 6)
    system.write("late", 1, "v", 6_000)
    clock.set(100_000)
    checker.tick()
    assert checker.stats["samples_shed"] == 1
    assert [key for _, key, _ in system.gets] == ["x", "x"], "the suspect is looked at again, the other one is not"


@pytest.mark.parametrize("records", [None, [{"at": "another shape"}]])
def test_an_unreadable_trace_store_leaves_the_cause_open(records):
    system, clock, checker = scripted(OLD)
    system.records = records
    run(checker, clock, 61)
    assert checker.findings_view()[0]["cause"] == "no_trace"


# -- the stream and the fleet ----------------------------------------------------------------
def test_silence_on_the_stream_grows_the_delay_and_heartbeats_keep_it_small():
    system, clock, checker = scripted(NEW)
    run(checker, clock, 40, heartbeat=lambda: system.write(None, 0, None, clock.now_ms()))
    assert checker.delay_ms() == {"stream": 0, "queue": 0, "delay": 0}
    run(checker, clock, 71)
    report = checker.report()
    assert report["stream_delay_ms"] == 31_000 and report["doubts"][0] == "behind"
    assert all(age["nines"] is None for age in report["ages"])


def test_a_dead_stream_is_named_and_recovers_from_the_same_offset():
    system, clock, checker = scripted(NEW)
    events, system.events = system.events, None
    run(checker, clock, 35)
    assert checker.report()["doubts"] == ["stream_lost", "no_samples"] and checker.stats["stream_failures"] == 35
    system.events = events
    system.write(None, 0, None, 35_000)
    checker.tick()
    assert by_age(checker, "consistent") == [1, 1, 1]
    assert checker.report()["doubts"] == ["no_samples"], "no write is 5 minutes old yet"


def test_trimmed_events_are_counted_and_stay_a_doubt_until_their_age_has_left_the_window():
    system, clock, checker = scripted(NEW, window_ms=120_000, alert_age_ms=60_000)
    system.first_offset = 7
    beat = lambda: system.write(None, 0, None, clock.now_ms())  # noqa: E731
    run(checker, clock, 60, heartbeat=beat)
    report = checker.report()
    assert report["events_missed"] == 7 and "events_missed" in report["doubts"]
    assert {"name": "CheckerBlind", "severity": "page"} in report["alerts"]
    run(checker, clock, 181, heartbeat=beat)
    assert "events_missed" in checker.report()["doubts"]
    run(checker, clock, 182, heartbeat=beat)
    assert "events_missed" not in checker.report()["doubts"]


def test_events_are_not_read_before_the_first_replica_is_known():
    system, clock, checker = scripted(NEW)
    names, system.names = system.names, None
    run(checker, clock, 10)
    assert checker.stats["events_read"] == 0 and checker.stats["discovery_failures"] == 10
    system.names = names
    run(checker, clock, 11)
    system.names = None  # later failures keep the last known list
    run(checker, clock, 20)
    assert by_age(checker, "consistent") == [1, 1, 1]


def test_samples_of_a_replica_that_left_are_dropped():
    system, clock, checker = scripted(OLD, ("r1", "r2"))
    run(checker, clock, 6)
    system.names.remove("r2")
    run(checker, clock, 61)
    assert checker.stats["samples_dropped"] == 1 and by_age(checker, "wrong")[0] == 1


def test_event_and_look_budgets_limit_one_tick():
    system = ScriptedSystem()
    system.answers["r1"] = MISS
    for i in range(10):
        system.write(f"k{i}", 1, "v", 0)
    clock = FakeClock(0)
    checker = ConsistencyChecker(system, clock, CheckerConfig(events_per_tick=4, looks_per_tick=3))
    clock.set(5_000)
    checker.tick()
    assert checker.stats["events_read"] == 4 and len(system.gets) == 3
    checker.tick()
    checker.tick()
    assert checker.stats["events_read"] == 10 and len(system.gets) == 9
    clock.set(9_000)
    assert checker.delay_ms()["queue"] == 4_000 and checker.report()["pending"] == 1


def test_sampling_follows_all_writes_of_a_key_or_none():
    system = ScriptedSystem()
    system.answers["r1"] = MISS
    for version in (1, 2, 3):
        for i in range(400):
            system.write(f"k{i}", version, "v", 0)
    clock = FakeClock(0)
    checkers = [ConsistencyChecker(system, clock, CheckerConfig(sample_rate=0.25, sample_seed=s)) for s in (0, 1)]
    clock.set(5_000)
    sampled = []
    for checker in checkers:
        system.gets.clear()
        checker.tick()
        keys = [key for _, key, _ in system.gets]
        assert all(keys.count(key) == 3 for key in keys)
        sampled.append(set(keys))
    assert 70 < len(sampled[0]) < 130
    assert sampled[0] != sampled[1], "another seed follows other keys"


# -- the report ------------------------------------------------------------------------------
def test_report_states_and_alerts():
    system, clock, checker = scripted(OLD, ("r1", "r2"), alert_age_ms=60_000)
    system.answers["r2"] = NEW
    beat = lambda: system.write(None, 0, None, clock.now_ms())  # noqa: E731
    assert checker.report()["state"] == "unknown", "no samples yet is not a clean result"
    run(checker, clock, 61, heartbeat=beat)
    report = checker.report()
    assert report["state"] == "inconsistent" and report["doubts"] == []
    assert report["alerts"] == [{"name": "CacheInconsistent", "severity": "page"}]
    assert report["replicas"]["r1"]["wrong"] == 1 and report["replicas"]["r2"]["wrong"] == 0
    assert report["ages"][0]["nines"] == 0.3 and report["samples_to_prove_objective"] == 30_000


def test_a_fault_within_the_objective_is_ok_and_old_results_leave_the_window():
    system, clock, checker = scripted(OLD, alert_age_ms=60_000, objective=0.4, window_ms=300_000)
    system.write("y", 1, None, 0)
    system.rows["y"] = Row(1, None)
    system.get = lambda replica, key, offset: OLD if key == "x" else MISS
    beat = lambda: system.write(None, 0, None, clock.now_ms())  # noqa: E731
    run(checker, clock, 61, heartbeat=beat)
    assert checker.report()["state"] == "ok" and checker.report()["ages"][0]["wrong"] == 1
    run(checker, clock, 420, heartbeat=beat)
    assert checker.report()["ages"][0]["wrong"] == 0
    run(checker, clock, 1_400, heartbeat=beat)
    system.write("z", 1, "v", 1_400_000)
    run(checker, clock, 1_406)
    assert len(checker._buckets) == 3, "one for each age of z; the counters of old steps are dropped"


def test_a_proven_fault_outranks_the_doubts():
    _, clock, checker = scripted(OLD, alert_age_ms=60_000)
    run(checker, clock, 100)
    report = checker.report()
    assert report["state"] == "inconsistent" and "behind" in report["doubts"]
    assert [a["name"] for a in report["alerts"]] == ["CacheInconsistent", "CheckerBlind"]


def test_only_the_newest_findings_are_kept():
    system, clock, checker = scripted(OLD, max_findings=2)
    system.write("y", 4, "new", 0)
    system.write("z", 4, "new", 0)
    run(checker, clock, 61)
    assert [f["key"] for f in checker.findings_view()] == ["y", "z"]


@pytest.mark.parametrize("bad", [
    {"report_ages_ms": ()}, {"report_ages_ms": (60_000, 65_000)}, {"report_ages_ms": (300_000, 60_000)},
    {"alert_age_ms": 61_000}, {"first_look_ms": 61_000},
])
def test_a_config_that_cannot_report_is_refused(bad):
    with pytest.raises(ValueError, match="age"):
        CheckerConfig(**bad)
