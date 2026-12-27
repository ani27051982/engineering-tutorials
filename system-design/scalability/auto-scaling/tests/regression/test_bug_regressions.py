"""Named regressions: each test is a bug this lesson's autoscaler had (or a classic autoscaler bug), fixed.

The name says the bug. If one of these fails, the bug is back.

Author: Animesh Kumar Dubey
"""

import time

import pytest

from autoscaler.clock import FakeClock
from autoscaler.controller import ControllerConfig
from autoscaler.engine import run
from autoscaler.fleet import BOOTING, READY, TERMINATED, Conflict, Fleet, FleetConfig
from autoscaler.http_api import MAX_IO_MS
from autoscaler.live import LiveConfig, LiveService, Rejected
from autoscaler.partitions import GroupConfig, simulate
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


def test_bug_rollback_waited_for_broken_instances_that_were_still_starting():
    clock = FakeClock(0)
    f = Fleet(clock, FleetConfig(min_size=1, max_size=10, initial=1, launch_timeout_s=300))
    f.deploy("v2", healthy=False)
    f.set_desired(10)
    clock.advance(100)                      # 9 broken ones run, none has reached the launch timeout yet
    f.tick()
    f.deploy("v1", healthy=True)            # the rollback
    assert f.count(BOOTING) == 9            # healthy ones launched at once in their place
    clock.advance(70)
    f.tick()
    assert f.ready_count == 10
    clock.advance(200)                      # past the launch timeout of the broken ones
    f.tick()
    assert f.failed_launches == 0 and clock.now() > f.breaker_open_until  # nothing charged to v1


def test_bug_failures_of_the_old_version_opened_the_breaker_of_the_new_one():
    clock = FakeClock(0)
    f = Fleet(clock, FleetConfig(min_size=1, max_size=10, initial=1, launch_timeout_s=60, boot_s=60))
    f.set_desired(5)                        # v1 serves, so its 4 starts are left alone by the deploy
    clock.advance(30)
    f.deploy("v2", healthy=True)
    assert f.count(BOOTING) == 4 and f.launches == 5
    clock.advance(30)
    f.tick()                                # too slow for the launch timeout: 4 failures of v1
    assert f.failed_launches == 4 and f.breaker_open_until < clock.now()
    assert f.active == 5                    # v2 takes their places at once


@pytest.mark.parametrize("batch", [3, 6, 9])
def test_bug_a_batch_of_failed_launches_opened_the_breaker_several_times(batch):
    clock = FakeClock(0)
    f = Fleet(clock, FleetConfig(min_size=1, max_size=40, initial=1, breaker_failures=3, breaker_backoff_s=300))
    f.deploy("v2", healthy=False)
    f.set_desired(1 + batch)
    clock.advance(f.config.launch_timeout_s)
    f.tick()
    assert f.failed_launches == batch
    assert f.breaker_open_until - clock.now() == 300  # the first pause, not 600 s for 6 or 1,200 s for 9


def test_bug_requests_longer_than_the_window_read_as_no_load_until_they_ended():
    cfg = LiveConfig()
    cfg.fleet.initial = 10
    clock = FakeClock(0)
    s = LiveService(cfg, clock=clock)
    busy = [inst for inst in s.fleet.ready for _ in range(inst.cap)]
    for inst in busy:
        s.fleet.start(inst, 0.0, 0.0)       # all 40 slots busy, for 10 s
    for _ in range(20):
        clock.advance(0.5)
        s.tick()
        assert s.pipeline.read().backlog == pytest.approx(4.0)  # was 0.0: the fleet shrank to 1 under full load
        assert s.fleet.desired == 10
    for inst in busy:
        s.fleet.finish(inst)
    clock.advance(0.5)
    s.tick()
    assert s.pipeline.read().backlog <= 4.0  # and no peak when they end: that work is already counted
    assert s.fleet.killed_requests == 0


def test_bug_the_live_drain_timeout_was_shorter_than_the_longest_request():
    longest_s = 2 * MAX_IO_MS / 1000        # the IO time doubles on a cold instance
    assert LiveConfig().fleet.drain_timeout_s > longest_s


def test_bug_an_exception_in_one_tick_ended_the_control_loop():
    cfg = LiveConfig(tick_s=0.01)
    cfg.stalled_after_s = 0.3
    s = LiveService(cfg)
    real, calls = s.controller.step, []

    def broken():
        calls.append(1)
        raise OverflowError("cannot convert float infinity to integer")

    def wait_for(condition):
        deadline = time.monotonic() + 10
        while not condition() and time.monotonic() < deadline:
            time.sleep(0.01)
        return condition()

    s.controller.step = broken
    s.controller.next_run = 0.0
    s.start()
    try:
        assert wait_for(lambda: len(calls) >= 3)          # it goes on trying
        assert wait_for(lambda: s.stalled())              # and says that it gets nothing done
        s.controller.step = real
        assert wait_for(lambda: s.controller.decisions)   # and decides again once the cause is gone
        assert wait_for(lambda: not s.stalled())
    finally:
        s.stop()


def test_bug_metrics_read_the_fleet_without_the_lock_while_it_scaled():
    s = LiveService(LiveConfig(), clock=FakeClock(0))
    held = []
    s.fleet.in_flight = lambda: held.append(s.cond._is_owned()) or 0
    s.registry.expose()
    assert held == [True]


def test_bug_every_scale_event_and_every_finished_load_was_kept_for_ever():
    s = LiveService(LiveConfig(), clock=FakeClock(0))
    for _ in range(3000):
        s.fleet.set_desired(2)
        s.fleet.set_desired(1)
    assert len(s.fleet.events) <= 1000
    assert s.state()["scale_events"] == {"up": 3000, "down": 3000}
    for _ in range(30):
        load = s.start_load(1, 1, io_ms=0, hash_rounds=0)["id"]
        deadline = time.monotonic() + 10
        while s.loads[load]["finished_at"] is None and time.monotonic() < deadline:
            time.sleep(0.001)
    assert [x["id"] for x in s.state()["loads"]] == [f"load-{n:04d}" for n in range(11, 31)]  # the last 20


def test_bug_a_rebalance_paused_one_second_less_than_configured():
    r = simulate(GroupConfig("one owner for 12 partitions", partitions=12, base_rate=480.0, rebalance_s=5.0))
    assert r["rebalances"] > 0
    assert r["paused_partition_s"] == 12 * 5 * r["rebalances"]  # eager: every partition, 5 s each time
