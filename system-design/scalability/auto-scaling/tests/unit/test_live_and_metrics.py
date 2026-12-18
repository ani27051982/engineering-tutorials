"""Unit: the live service on a fake clock (dispatch, shedding, deadlines, config CAS, faults) and the metrics registry.

Author: Animesh Kumar Dubey
"""

import threading
import time

import pytest

from autoscaler.clock import FakeClock
from autoscaler.fleet import FleetConfig
from autoscaler.live import ConfigConflict, LiveConfig, LiveService, Rejected
from autoscaler.metrics import Registry, parse_prometheus_text

pytestmark = pytest.mark.unit


def service(**kw) -> tuple[LiveService, FakeClock]:
    clock = FakeClock(0)
    return LiveService(LiveConfig(**kw), clock=clock), clock


def test_a_request_with_a_free_slot_is_served_and_counted():
    s, _ = service()
    r = s.submit(io_ms=0, hash_rounds=3, request_id="r1")
    assert r["instance"] == "i-0001" and len(r["digest"]) == 16
    assert s.m_requests.value(result="ok") == 1 and s.fleet.in_flight() == 0


def test_a_full_queue_sheds_the_request():
    s, _ = service(queue_limit=0)
    with pytest.raises(Rejected) as err:
        s.submit(io_ms=0)
    assert err.value.reason == "shed" and s.m_requests.value(result="shed") == 1


def test_a_request_that_finds_no_free_slot_before_its_deadline_times_out():
    s, _ = service(deadline_s=0.0)
    inst = s.fleet.ready[0]
    for _ in range(inst.cap):
        s.fleet.start(inst, 0, 0)
    with pytest.raises(Rejected) as err:
        s.submit(io_ms=0)
    assert err.value.reason == "timed_out" and not s.queue


def test_a_deep_queue_makes_the_controller_scale_up_within_one_decision():
    s, clock = service()
    s.queue.extend(object() for _ in range(40))  # 40 requests waiting on 1 instance: backlog 40, target 2
    clock.advance(0.5)
    s.tick()                                     # one scrape, then one decision
    assert s.fleet.desired == 5  # 20 wanted; scale-up limited to max(4, 100%) a step
    assert s.decisions()[-1]["action"] == "scale_up"


def test_config_changes_use_compare_and_set_on_the_generation():
    s, _ = service()
    assert s.update_config(0, max_size=6, target=3.0)["generation"] == 1
    with pytest.raises(ConfigConflict):
        s.update_config(0, min_size=2)
    assert s.config_view()["max"] == 6 and s.config_view()["target"] == 3.0


def test_faults_break_the_metrics_pipeline_and_the_launch_template():
    s, clock = service()
    s.set_faults(metrics_outage=True, bad_deploy=True)
    assert s.faults() == {"metrics_outage": True, "bad_deploy": True, "version": "v2-bad"}
    for _ in range(10):
        clock.advance(0.5)
        s.tick()
    assert s.decisions()[-1]["action"] == "frozen"
    assert s.set_faults(metrics_outage=False, bad_deploy=False)["version"] == "v1"


def test_a_request_on_an_instance_killed_by_scale_in_is_reported_lost():
    fleet = FleetConfig(min_size=1, max_size=4, initial=2, slots=4, drain=False, boot_s=1, app_start_s=0.2,
                        probe_period_s=0.2, warmup_s=0)
    s = LiveService(LiveConfig(fleet=fleet))
    out = {}

    def call():
        try:
            out["r"] = s.submit(io_ms=400, hash_rounds=1)
        except Rejected as err:
            out["err"] = err.reason

    t = threading.Thread(target=call)
    t.start()
    deadline = time.monotonic() + 5
    while s.fleet.in_flight() == 0 and time.monotonic() < deadline:
        time.sleep(0.005)
    with s.cond:
        busy = next(i for i in s.fleet.ready if i.busy == 1)
        other = next(i for i in s.fleet.ready if i is not busy)
        other.busy = 2          # the other instance looks busier, so the one serving our request is the victim
        s.fleet.set_desired(1)
        other.busy = 0
    t.join()
    assert out == {"err": "lost"} and s.fleet.killed_requests == 1


def test_registry_exposes_counters_gauges_and_histograms_in_prometheus_text():
    r = Registry()
    c = r.counter("jobs_total", "Jobs.", ["result"])
    c.inc(result="ok")
    c.inc(2, result="ok")
    r.gauge("depth", "Depth.", fn=lambda: 7)
    h = r.histogram("lat_seconds", "Latency.", (0.1, 1.0))
    for v in (0.05, 0.5, 2.0):
        h.observe(v)
    text = r.expose()
    m = parse_prometheus_text(text)
    assert m['jobs_total{result="ok"}'] == 3 and m["depth"] == 7
    assert m['lat_seconds_bucket{le="0.1"}'] == 1 and m['lat_seconds_bucket{le="+Inf"}'] == 3
    assert m["lat_seconds_count"] == 3 and "# TYPE lat_seconds histogram" in text
