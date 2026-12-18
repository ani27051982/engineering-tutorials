"""Named regressions: each test is a bug this lesson's autoscaler had (or a classic autoscaler bug), fixed.

The name says the bug. If one of these fails, the bug is back.

Author: Animesh Kumar Dubey
"""

import pytest

from autoscaler.clock import FakeClock
from autoscaler.controller import ControllerConfig
from autoscaler.engine import run
from autoscaler.fleet import READY, TERMINATED, Conflict, Fleet, FleetConfig
from autoscaler.live import LiveConfig, LiveService, Rejected
from autoscaler.policies import TargetTrackingPolicy, View
from autoscaler.signals import Aggregate, MetricsPipeline, Sample
from autoscaler.simulation import failure_runs

pytestmark = pytest.mark.regression


def _agg(ready: int, cpu: float) -> Aggregate:
    return Aggregate(0.0, 0.0, 4, ready, cpu, 0.0, 0.0, 0.0, None, 0.0, (cpu * ready, 0.0, 0.0, 0.0))


def test_bug_missing_metrics_read_as_zero_scaled_the_fleet_to_min():
    assert ControllerConfig().on_missing == "freeze"
    runs = {c.name: run(c) for c in failure_runs()["metrics_outage"]}
    zero, freeze = runs["outage, missing data read as 0"], runs["outage, scaler freezes"]
    assert zero["dropped"] > 1000 and freeze["dropped"] == 0
    assert freeze["decisions"]["frozen"] > 0


def test_bug_not_ready_instances_triggered_a_second_scale_up():
    # 6 ready at 90%, 4 more still booting: the 4 must count as capacity on the way, not as missing.
    r = TargetTrackingPolicy("cpu", 0.6).recommend(View(0.0, 10, 10, 6, 2, 40, _agg(6, 0.9)))
    assert r.desired == 10


def test_bug_scale_up_signal_shrank_the_fleet_while_launches_were_pending():
    # desired 10 but only 6 active (launches held back): high CPU must never answer "9".
    r = TargetTrackingPolicy("cpu", 0.6).recommend(View(0.0, 10, 6, 6, 2, 40, _agg(6, 0.9)))
    assert r.desired >= 10


def test_bug_scale_in_terminated_ready_instances_before_ones_still_booting():
    f = Fleet(FakeClock(0), FleetConfig(min_size=1, max_size=10, initial=3))
    f.set_desired(5)
    f.set_desired(3)
    assert [i.state for i in f.instances.values()] == [READY, READY, READY, TERMINATED, TERMINATED]


def test_bug_blind_write_of_desired_lost_a_concurrent_scale_up():
    f = Fleet(FakeClock(0), FleetConfig(min_size=2, max_size=40, initial=4))
    stale = f.generation
    f.set_desired(12, expected_generation=f.generation, actor="controller A")
    with pytest.raises(Conflict):
        f.set_desired(3, expected_generation=stale, actor="controller B")
    assert f.desired == 12


def test_bug_breaker_stayed_open_after_rollback():
    clock = FakeClock(0)
    f = Fleet(clock, FleetConfig(min_size=1, max_size=10, initial=1, launch_timeout_s=120, breaker_failures=3,
                                 breaker_backoff_s=300))
    f.deploy("v2", healthy=False)
    f.set_desired(4)
    clock.advance(120)
    f.tick()
    assert clock.now() < f.breaker_open_until
    f.deploy("v1", healthy=True)            # the rollback
    assert f.active == 4                    # relaunched at once, not 300 s later


def test_bug_killed_in_flight_requests_on_scale_in_without_draining():
    assert FleetConfig().drain is True
    f = Fleet(FakeClock(0), FleetConfig(min_size=1, max_size=10, initial=2, slots=4))
    a, b = f.ready
    f.start(a, 0, 1)
    f.start(a, 0, 1)
    f.start(b, 0, 1)
    f.set_desired(1)
    assert f.killed_requests == 0 and f.finish(b) is True


def test_bug_drained_instance_with_no_work_stayed_billed_until_the_drain_timeout():
    clock = FakeClock(0)
    f = Fleet(clock, FleetConfig(min_size=1, max_size=10, initial=2, drain_timeout_s=300))
    f.set_desired(1)
    clock.advance(100)
    f.tick()
    assert f.instance_seconds == pytest.approx(100)  # one instance for 100 s, the idle one stopped at once


def test_bug_fleet_rps_mixed_the_window_mean_with_the_newest_ready_count():
    clock = FakeClock(0)
    pipe = MetricsPipeline(clock, scrape_s=15, window_s=30)
    # 20 req/s both times: 2 instances at 10 each, then 10 instances at 2 each
    pipe.samples += [Sample(15, 2, 0.0, 0.0, 0, 0.0, None, 10.0, (0.0, 0.0, 0.0, 20.0)),
                     Sample(30, 10, 0.0, 0.0, 0, 0.0, None, 2.0, (0.0, 0.0, 0.0, 20.0))]
    clock.set(30)
    assert pipe.read().total("rps") == pytest.approx(20.0)  # not mean(10, 2) x 10 = 60


def test_bug_flapping_with_no_scale_down_window():
    from autoscaler.examples import stabilization
    runs = {r["config"]: r for r in stabilization()["runs"]}
    flappy, steady = runs["tolerance 0, no windows"], runs["tolerance 10%, down window 300 s"]
    assert flappy["scale_events"]["reversals"] > 10 and steady["scale_events"]["reversals"] <= 1
    assert ControllerConfig().down_window_s == 300


def test_bug_timed_out_request_removed_another_requests_queue_ticket():
    s = LiveService(LiveConfig(deadline_s=0.0), clock=FakeClock(0))
    inst = s.fleet.ready[0]
    for _ in range(inst.cap):
        s.fleet.start(inst, 0, 0)
    other = [None]                     # a waiting ticket that compares equal to the old list-shaped ones
    s.queue.append(other)
    with pytest.raises(Rejected):
        s.submit(io_ms=0)
    assert list(s.queue) == [other] and s.queue[0] is other
