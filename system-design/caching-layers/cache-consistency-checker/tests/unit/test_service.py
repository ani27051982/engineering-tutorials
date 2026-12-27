"""Unit tests of the service loop, its faults and its metrics, on a fake clock.

Author: Animesh Kumar Dubey
"""

import json
import logging
import threading

import pytest

from cachecheck import FakeClock
from cachecheck.metrics import expose, parse_metrics
from cachecheck.service import Service, demo_fleet

pytestmark = pytest.mark.unit


@pytest.fixture
def service():
    clock = FakeClock(0)
    return Service(demo_fleet(clock), clock)


@pytest.fixture
def ticking():
    clock = FakeClock(0)
    service = Service(demo_fleet(clock), clock)

    def run(ms):
        for _ in range(int(ms // 100)):
            clock.advance(100)
            service.step()

    return service, run


def test_one_heartbeat_a_second_and_one_log_line_per_state_change(ticking, caplog):
    service, run = ticking
    with caplog.at_level(logging.INFO, logger="cachecheck.service"):
        run(500)
        service.fleet.write("x", "v")
        run(2_600)
    assert service.checker.stats["events_read"] == 5, "four heartbeats and one write"
    lines = [json.loads(m) for m in caplog.messages]
    assert [(line["old"], line["new"]) for line in lines] == [("", "unknown"), ("unknown", "ok")]


def test_the_loop_steps_on_its_own_thread_until_stopped(ticking):
    service, _ = ticking
    stepped = threading.Event()
    service.step = stepped.set
    service.start(every_s=0.001)
    assert stepped.wait(5)
    service.stop()
    assert not service._thread.is_alive()


def test_one_failed_turn_is_logged_and_does_not_end_the_loop(ticking, caplog):
    """Bug: any exception ended the thread, and with it the whole server of ``make run``."""
    service, _ = ticking
    turns, stepped = [], threading.Event()

    def step():
        turns.append(1)
        if len(turns) == 1:
            raise RuntimeError("one bad turn")
        stepped.set()

    service.step = step
    with caplog.at_level(logging.ERROR, logger="cachecheck.service"):
        service.start(every_s=0.001)
        went_on = stepped.wait(5)
        service.stop()
    assert went_on
    [line] = [json.loads(m) for m in caplog.messages]
    assert (line["event"], line["error"]) == ("loop_error", "RuntimeError('one bad turn')")


def test_stop_without_start_is_harmless(service):
    service.stop()
    assert service._thread is None


def test_faults_by_name(service):
    fleet = service.fleet
    assert service.set_fault("lost_delete", True) and fleet.bugs == {"lost_delete"}
    assert service.set_fault("lost_delete", False) and fleet.bugs == set()
    assert service.set_fault("stream_lost", True) and not fleet.stream.connected
    assert service.set_fault("database_down", True) and not fleet.database_up
    assert service.set_fault("replica_down:r2", True) and not fleet._replicas["r2"].reachable
    assert not service.set_fault("replica_down:r9", True) and not service.set_fault("typo", True)


def test_metrics_show_the_state_the_delay_and_the_samples_but_no_keys(ticking):
    service, run = ticking
    service.fleet.load("secret-key", 1, "old")
    service.fleet.read("secret-key", "r1", fill_ms=0)
    service.fleet.plant("lost_delete")
    service.fleet.write("secret-key", "new")
    service.count_request("GET", "/report", 200, 0.002)
    run(1_500)
    text = expose(service.families())
    m = parse_metrics(text)
    assert m['cachecheck_state{state="inconsistent"}'] == 1 and m['cachecheck_state{state="ok"}'] == 0
    assert m['cachecheck_samples_total{age_ms="1000",replica="r1",result="wrong"}'] == 1
    assert m['cachecheck_samples_total{age_ms="1000",replica="r2",result="consistent"}'] == 1
    assert m['cachecheck_nines{age_ms="1000",bound="measured"}'] == 0.47
    assert m['cachecheck_work_total{kind="suspects"}'] == 1
    assert m['cachecheck_trace_records_total{kind="kept"}'] == service.fleet.tracer.kept > 0
    assert m['http_requests_total{method="GET",route="/report",status="200"}'] == 1
    assert "secret-key" not in text


def test_nines_disappear_from_metrics_while_the_state_is_unknown(ticking):
    service, run = ticking
    service.fleet.write("x", "v")
    run(1_500)
    assert "cachecheck_nines{" in expose(service.families())
    service.set_fault("stream_lost", True)
    run(4_000)
    text = expose(service.families())
    assert 'cachecheck_state{state="unknown"} 1' in text and "cachecheck_nines{" not in text
