"""The failure test: when the checker cannot see, it must say "unknown", never "ok", and then recover.

Two real servers: one runs the fleet, the other the checker, which knows only
the port of the first. A fake clock moves both, so nothing depends on speed.

Author: Animesh Kumar Dubey
"""

import pytest

pytestmark = pytest.mark.integration


def healthy_start(watched):
    """A few clean writes: the state is ``ok`` before anything breaks."""
    for i in range(10):
        watched.system.put(f"start-{i}", "v")
    watched.run(2_000)
    assert watched.report()["state"] == "ok"


def lose_a_delete(watched, key):
    """Put a wrong entry into r1 while the checker is blind."""
    watched.fleet.read(key, "r1", fill_ms=0)
    watched.fleet.plant("lost_delete")
    watched.fleet.write(key, "new")
    watched.clock.advance(100)
    watched.fleet.fix("lost_delete")
    assert watched.fleet.is_wrong("r1", key)


def test_a_dead_system_server_makes_the_report_unknown_and_the_checker_recovers(watched, open_server):
    healthy_start(watched)
    port = watched.system.port
    watched.system.close()  # connection refused from now on: no stream, no replicas, no database
    watched.monitor.checker._client._connection.close()  # a dead process drops its open connections too
    lose_a_delete(watched, "start-0")
    watched.run(8_000)
    report = watched.report()
    assert report["state"] == "unknown" and "stream_lost" in report["doubts"]
    assert 7_900 <= report["delay_ms"] <= 10_000, "the checker reports how far behind it is"
    assert all(age["nines"] is None for age in report["ages"]), "no figure may survive from the time before"
    assert {"name": "CheckerBlind", "severity": "page"} in report["alerts"]

    watched.system = open_server(watched.system_service(), port)
    watched.run(4_000)
    report = watched.report()
    assert report["delay_ms"] < 1_000 and "stream_lost" not in report["doubts"]
    [finding] = watched.api.call("GET", "/findings")[2]["findings"]
    assert (finding["key"], finding["replica"], finding["cause"]) == ("start-0", "r1", "lost_delete")
    assert finding["wrong_at_ms"] == [10_000], "the first two ages passed unseen and are unknown"
    assert [age["unknown"] for age in report["ages"]] == [3, 3, 0]


def test_a_stream_that_is_lost_alone_is_unknown_although_every_replica_answers(watched):
    healthy_start(watched)
    watched.system.call("PUT", "/faults/stream_lost")
    lose_a_delete(watched, "start-1")
    watched.run(5_000)
    report = watched.report()
    assert report["state"] == "unknown" and report["doubts"] == ["stream_lost"]
    assert sum(age["wrong"] for age in report["ages"]) == 0, "counting wrong answers would look clean here"
    watched.system.call("DELETE", "/faults/stream_lost")
    watched.run(6_000)
    assert watched.report()["ages"][2]["wrong"] == 1


def test_events_trimmed_while_the_checker_was_away_are_never_called_clean(watched):
    healthy_start(watched)
    watched.system.call("PUT", "/faults/stream_lost")
    lose_a_delete(watched, "start-2")
    watched.run(5_000)
    stream = watched.fleet.stream
    lost = stream.end_offset - watched.monitor.checker._next_offset
    del stream._events[:]
    stream.first_offset += lost + watched.monitor.checker._next_offset - stream.first_offset
    watched.system.call("DELETE", "/faults/stream_lost")
    watched.system.put("after", "v")
    watched.run(2_000)
    report = watched.report()
    assert report["events_missed"] == lost > 0
    assert report["state"] == "unknown" and "events_missed" in report["doubts"]
    for _ in range(60):  # one window later the gap no longer touches the report
        watched.system.put("later", "v")
        watched.run(1_000)
    assert watched.report()["state"] == "ok"
    assert watched.fleet.is_wrong("r1", "start-2"), "ok speaks for the window, not for the trimmed write"


def test_a_checker_that_is_too_slow_reports_its_delay_and_catches_up(watched):
    healthy_start(watched)
    checker = watched.monitor.checker
    object.__setattr__(checker.config, "looks_per_tick", 1)
    for i in range(100):
        watched.system.put(f"burst-{i}", "v")
    watched.run(5_000)
    report = watched.report()
    assert report["state"] == "unknown" and "behind" in report["doubts"]
    assert report["queue_delay_ms"] > 3_000 and report["pending"] > 200
    object.__setattr__(checker.config, "looks_per_tick", 1_000)
    watched.run(61_000)
    watched.system.put("after", "v")
    watched.run(1_000)
    report = watched.report()
    assert report["state"] == "ok" and report["delay_ms"] < 1_000


def test_a_replica_that_does_not_answer_is_unknown_not_consistent(watched):
    healthy_start(watched)
    watched.system.call("PUT", "/faults/replica_down:r2")
    watched.system.put("x", "v")
    watched.run(5_000)
    report = watched.report()
    assert report["state"] == "unknown" and "replica_silent:r2" in report["doubts"]
    r2, r1 = report["replicas"]["r2"], report["replicas"]["r1"]
    assert r2["unknown"] == 1 and r2["nines"] is None and r1["unknown"] == 0
    assert report["ages"][0]["wrong"] == 0
    watched.system.call("DELETE", "/faults/replica_down:r2")
    watched.system.put("y", "v")  # the next look at r2 is what ends its silence
    watched.run(1_000)
    assert "replica_silent:r2" not in watched.report()["doubts"]
    watched.run(60_000)
    watched.system.put("z", "v")
    watched.run(1_000)
    assert watched.report()["state"] == "ok"
