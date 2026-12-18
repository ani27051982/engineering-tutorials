"""Unit: the control loop: stale metrics, stabilisation windows, cooldown, rate limits, compare-and-set.

Author: Animesh Kumar Dubey
"""

import pytest

from autoscaler.controller import Controller, ControllerConfig
from autoscaler.policies import Recommendation, TargetTrackingPolicy
from autoscaler.signals import MetricsPipeline
from tests.unit.helpers import fleet, sample

pytestmark = pytest.mark.unit


class Scripted:
    """Recommends the next value of a list each time it is asked."""

    name, metric = "scripted", None

    def __init__(self, values):
        self.values = list(values)

    def recommend(self, view):
        return Recommendation(self.values.pop(0) if len(self.values) > 1 else self.values[0], "scripted")


def setup(policy, initial=4, **cfg):
    f, clock = fleet(initial=initial, max_size=40)
    pipe = MetricsPipeline(clock, scrape_s=15, window_s=15)
    ctl = Controller(clock, f, pipe, policy, ControllerConfig(**{"interval_s": 15, **cfg}))
    return f, clock, pipe, ctl


def step(clock, pipe, ctl, cpu=0.0, ready=4, scrape=True):
    clock.advance(15)
    if scrape:
        pipe.samples.append(sample(clock.now(), ready, cpu=cpu))
    return ctl.step()


def test_no_metrics_at_all_freezes_the_size():
    f, clock, pipe, ctl = setup(TargetTrackingPolicy("cpu", 0.6))
    d = step(clock, pipe, ctl, scrape=False)
    assert d.action == "frozen" and f.desired == 4


def test_stale_metrics_freeze_the_size_instead_of_reading_as_zero_load():
    f, clock, pipe, ctl = setup(TargetTrackingPolicy("cpu", 0.6), down_window_s=0)
    step(clock, pipe, ctl, cpu=0.6)
    for _ in range(7):
        d = step(clock, pipe, ctl, scrape=False)
    assert d.action == "frozen" and "old" in d.reason and f.desired == 4


def test_missing_metrics_read_as_zero_shrink_the_fleet_when_configured_to():
    f, clock, pipe, ctl = setup(TargetTrackingPolicy("cpu", 0.6), down_window_s=0, on_missing="zero")
    step(clock, pipe, ctl, cpu=0.6)
    for _ in range(7):
        step(clock, pipe, ctl, scrape=False)
    assert f.desired == f.config.min_size


def test_the_down_window_keeps_the_highest_recommendation_of_the_window():
    f, clock, pipe, ctl = setup(Scripted([9, 3, 3, 3, 3, 3]), down_window_s=60, max_up=None)
    got = [step(clock, pipe, ctl).desired_after for _ in range(6)]
    assert got == [9, 9, 9, 9, 9, 3]


def test_the_up_window_keeps_the_lowest_recommendation_of_the_window():
    f, clock, pipe, ctl = setup(Scripted([4, 9, 9, 9]), up_window_s=30, down_window_s=0, max_up=None)
    got = [step(clock, pipe, ctl).desired_after for _ in range(4)]
    assert got == [4, 4, 4, 9]


def test_cooldown_skips_decisions_after_a_scale_event():
    f, clock, pipe, ctl = setup(Scripted([6, 9, 12]), cooldown_s=30, down_window_s=0, max_up=None)
    actions = [step(clock, pipe, ctl).action for _ in range(3)]
    assert actions == ["scale_up", "cooldown", "scale_up"] and f.desired == 9


def test_scale_up_is_rate_limited_to_max_of_4_instances_or_100_percent_a_step():
    f, clock, pipe, ctl = setup(Scripted([40]), initial=2, down_window_s=0, max_up=(4, 1.0))
    got = [step(clock, pipe, ctl).desired_after for _ in range(4)]
    assert got == [6, 12, 24, 40]


def test_a_concurrent_write_between_plan_and_commit_is_a_conflict_not_a_lost_update():
    f, clock, pipe, ctl = setup(Scripted([2]), down_window_s=0)
    clock.advance(15)
    pipe.samples.append(sample(clock.now(), 4))
    plan = ctl.plan()
    f.set_desired(12, actor="operator")
    d = ctl.commit(plan)
    assert d.action == "conflict" and f.desired == 12
