"""Unit: every policy's arithmetic and the seasonal forecaster.

Author: Animesh Kumar Dubey
"""

import pytest

from autoscaler.policies import (
    FixedPolicy,
    PredictivePolicy,
    ScheduledPolicy,
    SeasonalForecaster,
    StepPolicy,
    TargetTrackingPolicy,
    ThresholdPolicy,
    View,
)
from autoscaler.workload import daily
from tests.unit.helpers import agg

pytestmark = pytest.mark.unit


def view(desired, active, a, now=0.0):
    return View(now, desired, active, a.ready, 1, 100, a)


@pytest.mark.parametrize("cpu,expected", [(0.90, 6), (0.63, 4), (0.57, 4), (0.20, 2)])
def test_target_tracking_is_ceil_current_times_metric_over_target_with_a_tolerance_band(cpu, expected):
    assert TargetTrackingPolicy("cpu", 0.6).recommend(view(4, 4, agg(4, cpu=cpu))).desired == expected


def test_instances_that_are_not_ready_count_as_using_nothing():
    # 6 ready at 90% while 4 boot: 5.4 / (0.6 x 10) = 0.9, inside the band, so no second scale-up
    r = TargetTrackingPolicy("cpu", 0.6).recommend(view(10, 10, agg(6, cpu=0.9)))
    assert r.desired == 10 and "within tolerance" in r.reason


def test_cpu_saturates_at_100_percent_so_one_cpu_step_is_at_most_x_1_67():
    r = TargetTrackingPolicy("cpu", 0.6).recommend(view(4, 4, agg(4, cpu=1.0, rps=30.0)))
    assert r.desired == 7
    r = TargetTrackingPolicy("rps", 6.0).recommend(view(4, 4, agg(4, cpu=1.0, rps=30.0)))
    assert r.desired == 20


def test_latency_target_scales_the_current_size_by_the_ratio():
    p = TargetTrackingPolicy("latency", 0.6)
    assert p.recommend(view(4, 4, agg(4, p95=0.9))).desired == 6
    assert p.recommend(view(4, 4, agg(4))).desired == 4  # no completed requests: hold


def test_threshold_moves_one_at_a_time_and_step_moves_by_the_size_of_the_breach():
    th, st = ThresholdPolicy("cpu", 0.7, 0.3, 1), StepPolicy("cpu")
    got = [(th.recommend(view(10, 10, agg(10, cpu=c))).desired, st.recommend(view(10, 10, agg(10, cpu=c))).desired)
           for c in (0.2, 0.5, 0.72, 0.88, 0.97)]
    assert got == [(9, 9), (10, 10), (11, 11), (11, 13), (11, 15)]


def test_fixed_policy_always_asks_for_the_same_size():
    assert FixedPolicy(7).recommend(view(3, 3, agg(3, cpu=0.99))).desired == 7


def test_the_seasonal_forecaster_learns_the_daily_shape():
    shape = daily(10, 60, 1800)
    points = [(d * 1800 + t, shape(t)) for d in range(3) for t in range(0, 1800, 10)]
    f = SeasonalForecaster(1800, 60).fit(points)
    for t in (0, 450, 900, 1350):
        assert f.forecast(t) == pytest.approx(shape(t), rel=0.03, abs=0.5)
    assert f.forecast(900 + 1800 * 5) == pytest.approx(f.forecast(900))


def test_predictive_takes_the_larger_of_the_forecast_and_the_reactive_answer():
    f = SeasonalForecaster(1800, 60).fit([(t, 60.0) for t in range(0, 1800, 10)])
    p = PredictivePolicy(f, rps_per_instance=6, lead_s=140, margin=1.1, reactive=TargetTrackingPolicy("cpu", 0.6))
    assert p.planned(0) == 11
    assert p.recommend(view(4, 4, agg(4, cpu=0.6))).desired == 11
    assert p.recommend(view(20, 20, agg(20, cpu=0.9))).desired == 30


def test_a_scheduled_floor_applies_only_inside_its_window():
    p = ScheduledPolicy([(450, 990, 34)], TargetTrackingPolicy("cpu", 0.6))
    a = agg(4, cpu=0.6)
    assert [p.recommend(view(4, 4, a, now=t)).desired for t in (449, 450, 989, 990)] == [4, 34, 34, 4]
