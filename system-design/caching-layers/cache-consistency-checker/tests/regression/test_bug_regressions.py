"""Named regressions: each test guards against one bug that is easy to put into a consistency checker.

The test name says which bug. Read the docstring before "fixing" a failure.

Author: Animesh Kumar Dubey
"""

import threading

import pytest

from cachecheck import (BUGS, Answer, CheckerConfig, ConsistencyChecker, FakeClock, Fleet, Row, Tracer, diagnose, judge,
                        nines)
from cachecheck.model import digest_of, stable_hash
from cachecheck.simulation import CAUSE_OF
from tests.helpers import MISS, NEW, NOT_FOUND, OLD, by_age, run, scripted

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


def one_wrong_of(count, **config):
    """``count`` writes at time 0 on one replica that answers all of them right, except ``x``."""
    system, clock, checker = scripted(OLD, **config)
    for i in range(count - 1):
        system.write(f"k{i}", 1, "v", 0)
    system.get = lambda replica, key, offset: OLD if key == "x" else MISS
    return system, clock, checker


def test_right_samples_left_the_window_before_the_wrong_one_and_the_share_jumped():
    """Bug: a right sample was counted for every age at its first look, 5 s after the write, and a
    wrong one minutes later. When the writes stopped, the right ones left the window first, and
    1 wrong of 100 became 1 wrong of 1, with a page in the middle of the night."""
    system, clock, checker = one_wrong_of(100, objective=0.95)
    seen = []
    while clock.now_ms() < 21 * 60_000:
        run(checker, clock, clock.now_ms() / 1000 + 10, heartbeat=lambda: system.write(None, 0, None, clock.now_ms()))
        report = checker.report()
        figures = tuple((age["consistent"], age["wrong"]) for age in report["ages"])
        if not seen or seen[-1] != (report["state"], figures):
            seen.append((report["state"], figures))
    none, all_100 = (0, 0), (99, 1)
    assert seen == [("unknown", (none, none, none)),
                    ("unknown", (all_100, none, none)),  # 1 minute after the writes
                    ("ok", (all_100, all_100, none)),  # 5 minutes, the alert age
                    ("ok", (all_100, all_100, all_100)),
                    ("ok", (none, all_100, all_100)),  # 16 minutes: the first age leaves the window as a whole
                    ("unknown", (none, none, all_100))]


def test_events_that_were_trimmed_left_the_doubt_before_their_age_left_the_window():
    """Bug: the doubt about lost events ended one window after the gap. The 5 minute results of
    the lost writes would have been in the window for 5 minutes longer."""
    system, clock, checker = scripted(NEW, window_ms=600_000)
    system.first_offset = 7

    def write():
        system.write("y", clock.now_ms(), "new", clock.now_ms())
        system.get = lambda replica, key, offset: MISS

    run(checker, clock, 900, heartbeat=write)
    report = checker.report()
    assert report["doubts"] == ["events_missed"] and report["ages"][1]["nines"] is None
    assert report["ages"][0]["nines"] is not None, "the 1 minute results of the lost writes are gone since minute 11"
    run(checker, clock, 902, heartbeat=write)
    assert checker.report()["doubts"] == []


def test_a_lost_delete_was_called_late_because_it_arrived_after_the_trace_window():
    """Bug: no "received" record was always read as "not received yet", even when the replica had
    just said that it has processed the write. And the cause was never looked at again."""
    for lag_ms, first, last in ((30_000, ("lost", "outside_window"), ("lost", "outside_window")),
                                (150_000, ("late", "delivery_late"), ("lost", "outside_window"))):
        clock = FakeClock(0)
        fleet = Fleet(clock, ("r1",), lag_ms=lag_ms, lost_one_in=1)
        checker = ConsistencyChecker(fleet, clock)
        fleet.load("x", 3, "old")
        fleet.read("x", "r1", fill_ms=0)
        fleet.plant("lost_delete")
        fleet.write("x", "new")
        run(checker, clock, 60, heartbeat=fleet.heartbeat)
        [finding] = checker.findings_view()
        run(checker, clock, 301, heartbeat=fleet.heartbeat)
        [later] = checker.findings_view()
        assert ((finding["kind"], finding["cause"]), (later["kind"], later["cause"])) == (first, last)


def test_unknown_samples_that_could_break_the_objective_were_reported_as_ok():
    """Bug: up to 1% unknown samples raised no doubt, while the objective allows 0.01% wrong. With
    the database down no suspect can be settled, and 5 in 1,000 wrong entries read "ok, at least
    2.52 nines"."""
    system, clock, checker = scripted(OLD, alert_age_ms=60_000)
    system.get = lambda replica, key, offset: OLD if key == "x" else MISS
    for i in range(995):
        system.write(f"k{i}", 1, "v", 0)
    for _ in range(4):
        system.write("x", 4, "new", 0)
    system.rows["x"] = None
    run(checker, clock, 61, heartbeat=lambda: system.write(None, 0, None, clock.now_ms()))
    report = checker.report()
    assert report["ages"][0]["unknown"] == 5 and report["ages"][0]["unknown_share"] == 0.005
    assert report["state"] == "unknown" and report["doubts"] == ["unknown_samples"]
    assert (report["ages"][0]["nines"], report["ages"][0]["bound"]) == (2.09, "at least"), "all 5 may be wrong"


def test_a_checker_without_service_discovery_did_not_say_that_its_list_is_old():
    """Bug: a failed look-up of the replicas was only counted. A replica that joined in the
    meantime was never asked, and the state stayed ok."""
    system, clock, checker = scripted(NEW, ("r1", "r2"), alert_age_ms=60_000)
    beat = lambda: system.write(None, 0, None, clock.now_ms())  # noqa: E731
    run(checker, clock, 65, heartbeat=beat)
    names, system.names = system.names, None
    run(checker, clock, 95, heartbeat=beat)
    assert checker.report()["state"] == "ok", "a short failure is not worth a doubt"
    run(checker, clock, 97, heartbeat=beat)
    report = checker.report()
    assert report["state"] == "unknown" and report["doubts"] == ["discovery_lost"]
    assert report["ages"][0]["nines"] is None and report["replicas"]["r1"]["nines"] is not None
    assert report["alerts"] == [{"name": "CheckerBlind", "severity": "ticket"}]
    system.names = names
    run(checker, clock, 98, heartbeat=beat)
    assert checker.report()["doubts"] == []


def test_a_look_after_the_grace_decided_the_age_because_a_tick_had_only_one_time():
    """Bug: the clock was read once per tick. With 10 ms per answer and 1,000 samples the last
    answers came 10 s later, after the grace, and still counted for the 1 minute age."""
    system, clock, checker = scripted(OLD)
    for i in range(999):
        system.write(f"k{i}", 4, "new", 0)

    def slow(replica, key, offset):
        clock.advance(10)
        return OLD

    system.get = slow
    clock.set(60_000)
    checker.tick()
    assert by_age(checker, "wrong")[0] == 601 and by_age(checker, "unknown")[0] == 399


def test_a_database_row_that_was_read_before_the_answer_made_a_false_alarm():
    """Bug: one row per key and tick served every answer of that tick. "Not found" was compared
    with a row from before the delete that made it right."""
    system, clock, checker = scripted(OLD, ("r1", "r2"))

    def get(replica, key, offset):
        clock.advance(5)
        if replica == "r1":
            return OLD
        system.rows["x"] = Row(5, None)  # the row is deleted while the tick runs, and r2 caches that
        return NOT_FOUND

    system.get = get
    clock.set(60_000)
    checker.tick()
    assert [f.replica for f in checker.findings.values()] == ["r1"]


def test_a_report_had_to_wait_until_the_network_calls_of_a_tick_were_done():
    """Bug: a tick held the lock during its calls. One call that hangs made the report hang too,
    instead of showing the delay."""
    system, clock, checker = scripted(OLD)
    asked, go_on, reports = threading.Event(), threading.Event(), []

    def hang(replica, key, offset):
        asked.set()
        assert go_on.wait(30)
        return OLD

    system.get = hang
    clock.set(5_000)
    tick = threading.Thread(target=checker.tick, daemon=True)
    tick.start()
    assert asked.wait(30)
    clock.set(50_000)
    reader = threading.Thread(target=lambda: reports.append(checker.report()), daemon=True)
    reader.start()
    reader.join(10)
    waiting = reader.is_alive()
    go_on.set()
    tick.join(30)
    reader.join(30)
    assert not waiting
    assert reports[0]["pending"] == 1 and reports[0]["queue_delay_ms"] == 45_000, "the look in hand still counts"
    assert checker.report()["pending"] == 1 and len(checker._heap) == 1


def test_a_finding_that_was_thrown_out_came_back_as_a_new_one_at_the_next_age():
    """Bug: with more findings than ``max_findings``, the oldest were thrown out at 1 minute. At 5
    minutes they came back, without their first report, and threw out the others."""
    system, clock, checker = scripted(OLD, max_findings=2)
    system.write("y", 4, "new", 0)
    system.write("z", 4, "new", 0)
    run(checker, clock, 301)
    findings = checker.findings_view()
    assert [(f["key"], f["reported_ms"], f["wrong_at_ms"]) for f in findings] == \
        [("y", 60_000, [60_000, 300_000]), ("z", 60_000, [60_000, 300_000])]
    assert checker.stats["findings_dropped"] == 1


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
