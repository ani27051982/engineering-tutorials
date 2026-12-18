"""Unit: the fleet's lifecycle, desired size, scale-in order, draining, launch failures and billing.

Author: Animesh Kumar Dubey
"""

import pytest

from autoscaler.fleet import BOOTING, DRAINING, READY, STARTING, TERMINATED, Conflict
from tests.unit.helpers import fleet

pytestmark = pytest.mark.unit


def test_a_new_instance_is_ready_only_after_boot_and_the_readiness_probe():
    f, clock = fleet(initial=1)
    assert f.config.time_to_ready_s == 70  # boot 60 + app start 10, seen by the next probe (every 10 s)
    f.set_desired(2)
    new = [i for i in f.instances.values() if i.state == BOOTING]
    assert len(new) == 1 and f.ready_count == 1
    clock.advance(60)
    f.tick()
    assert new[0].state == STARTING and f.ready_count == 1
    clock.advance(10)
    f.tick()
    assert new[0].state == READY and f.ready_count == 2


def test_desired_is_clamped_to_min_and_max():
    f, _ = fleet(initial=2, min_size=2, max_size=5)
    assert [f.set_desired(n) for n in (0, 4, 50)] == [2, 4, 5]


def test_compare_and_set_rejects_a_writer_that_read_an_old_generation():
    f, _ = fleet(initial=2)
    gen = f.generation
    f.set_desired(6, expected_generation=gen)
    with pytest.raises(Conflict):
        f.set_desired(3, expected_generation=gen)
    assert f.desired == 6


def test_scale_in_removes_instances_that_are_not_ready_first_then_the_least_busy():
    f, _ = fleet(initial=4)
    for inst, busy in zip(f.ready, (3, 0, 1, 2)):
        inst.busy = busy
    f.set_desired(6)  # two booting
    f.set_desired(3)  # remove three
    states = {i.id: i.state for i in f.instances.values()}
    assert states == {"i-0001": READY, "i-0002": TERMINATED, "i-0003": READY, "i-0004": READY,
                      "i-0005": TERMINATED, "i-0006": TERMINATED}


def test_a_draining_instance_finishes_its_requests_and_takes_no_new_ones():
    f, clock = fleet(initial=2, slots=4)
    a, b = f.ready
    f.start(a, 0.1, 1.0)
    f.start(a, 0.1, 1.0)
    f.start(b, 0.1, 1.0)
    f.set_desired(1)  # b is the least busy, so it drains
    assert b.state == DRAINING and f.pick() is a
    assert f.finish(b) is True
    assert b.state == TERMINATED and f.killed_requests == 0


def test_drain_timeout_kills_what_is_left_and_those_requests_are_lost():
    f, clock = fleet(initial=2, drain_timeout_s=30)
    a, b = f.ready
    f.start(a, 0.1, 100.0)
    f.start(a, 0.1, 100.0)
    f.start(b, 0.1, 100.0)
    f.set_desired(1)
    clock.advance(30)
    f.tick()
    assert b.state == TERMINATED and f.killed_requests == 1
    assert f.finish(b) is False  # the caller learns its request was lost


def test_scale_in_without_draining_kills_in_flight_work():
    f, _ = fleet(initial=2, drain=False)
    a, b = f.ready
    for _ in range(3):
        f.start(a, 0.1, 1.0)
    f.start(b, 0.1, 1.0)
    f.start(b, 0.1, 1.0)
    f.set_desired(1)
    assert b.state == TERMINATED and f.killed_requests == 2


def test_launches_of_a_bad_version_fail_at_the_launch_timeout_and_are_replaced():
    f, clock = fleet(initial=1, launch_timeout_s=120, breaker=False)
    f.deploy("v2", healthy=False)
    f.set_desired(2)
    clock.advance(120)
    f.tick()
    assert f.failed_launches == 1 and f.active == 2 and f.launches == 3


def test_the_launch_breaker_opens_after_three_failures_and_pauses_launches():
    f, clock = fleet(initial=1, launch_timeout_s=120, breaker_failures=3, breaker_backoff_s=300)
    f.deploy("v2", healthy=False)
    f.set_desired(4)
    clock.advance(120)
    f.tick()
    assert f.failed_launches == 3
    assert f.active == 1  # nothing relaunched while the breaker is open
    clock.advance(299)
    f.tick()
    assert f.active == 1
    clock.advance(1)
    f.tick()
    assert f.active == 4


def test_instance_seconds_bill_booting_and_draining_instances():
    f, clock = fleet(initial=1)
    f.set_desired(2)
    clock.advance(10)
    f.tick()
    assert f.instance_seconds == pytest.approx(20)
    assert f.never_ready_seconds == 0
    f.set_desired(1)  # the booting one is cancelled: billed 10 s, never ready
    assert f.never_ready_seconds == pytest.approx(10)


def test_slow_start_gives_a_new_instance_a_share_of_its_slots():
    f, clock = fleet(initial=1, slots=4, warmup_s=60, slow_start=True, slow_start_floor=0.25)
    f.set_desired(2)
    clock.advance(70)
    f.tick()
    new = f.ready[-1]
    assert new.cap == 1
    clock.advance(30)
    f.tick()
    assert new.cap == 2
    clock.advance(30)
    f.tick()
    assert new.cap == 4


def test_a_new_instance_starts_with_a_cold_cache():
    f, clock = fleet(initial=1, cache_warm_requests=10)
    f.set_desired(2)
    clock.advance(70)
    f.tick()
    new = f.ready[-1]
    assert f.miss_share(new) == 1.0 and f.miss_share(f.ready[0]) == 0.0
    for _ in range(5):
        f.start(new, 0, 0)
        f.finish(new)
    assert f.miss_share(new) == 0.5
