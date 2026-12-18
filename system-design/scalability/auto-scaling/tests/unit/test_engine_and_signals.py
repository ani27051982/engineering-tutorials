"""Unit: the metrics pipeline, the simulation engine's accounting, and the consumer group.

Author: Animesh Kumar Dubey
"""

import pytest

from autoscaler.engine import SimConfig, run
from autoscaler.partitions import ConsumerGroup, GroupConfig, assign, simulate, throughput_table
from autoscaler.policies import FixedPolicy, TargetTrackingPolicy
from autoscaler.signals import MetricsPipeline, percentile
from autoscaler.simulation import fleet_config
from autoscaler.workload import flash, steady
from tests.unit.helpers import fleet, sample

pytestmark = pytest.mark.unit


def test_percentile_uses_the_nearest_rank():
    xs = sorted(float(i) for i in range(1, 101))
    assert percentile(xs, 0.5) == 50 and percentile(xs, 0.99) == 99 and percentile(xs, 1.0) == 100


def test_pipeline_averages_over_the_window_and_reports_the_age_of_the_newest_sample():
    f, clock = fleet(initial=2)
    pipe = MetricsPipeline(clock, scrape_s=15, window_s=30)
    for t, cpu in ((15, 0.2), (30, 0.4), (45, 0.6)):
        pipe.samples.append(sample(t, 2, cpu=cpu))
    clock.set(50)
    a = pipe.read()
    assert a.cpu == pytest.approx(0.5) and a.age_s == pytest.approx(5) and a.samples == 2


def test_pipeline_lag_hides_the_newest_samples():
    f, clock = fleet(initial=2)
    pipe = MetricsPipeline(clock, scrape_s=15, window_s=30, lag_s=20)
    pipe.samples.append(sample(15, 2, cpu=0.2))
    pipe.samples.append(sample(30, 2, cpu=0.9))
    clock.set(40)
    assert pipe.read().cpu == pytest.approx(0.2)


def test_an_outage_drops_scrapes():
    f, clock = fleet(initial=2)
    pipe = MetricsPipeline(clock, scrape_s=15, window_s=30)
    pipe.outage = True
    clock.advance(15)
    assert pipe.scrape(f, 0, [], 0) is None and pipe.dropped == 1 and pipe.read() is None


def _small(policy, shape=steady(20), **kw):
    return SimConfig("t", shape, policy, 600, fleet=fleet_config(initial=4), seed=3, **kw)


def test_the_engine_is_deterministic_for_a_seed():
    cfg = _small(TargetTrackingPolicy("cpu", 0.6), flash(10, 4, 200, rise_s=30, hold_s=200))
    assert run(cfg) == run(cfg)


def test_every_request_is_served_or_counted_as_dropped():
    r = run(_small(TargetTrackingPolicy("cpu", 0.6), flash(10, 6, 200, rise_s=10, hold_s=200)))
    assert r["requests"] == r["served"] + r["shed"] + r["timed_out"] + r["lost"]
    assert r["dropped"] > 0 and r["scale_events"]["up"] > 0


def test_a_fixed_fleet_never_scales_and_bills_size_times_time():
    r = run(_small(FixedPolicy(4)))
    assert r["scale_events"] == {"up": 0, "down": 0, "reversals": 0}
    assert r["instance_hours"] == pytest.approx(4 * 600 / 3600, abs=0.001)


def test_round_robin_assignment_leaves_consumers_above_the_partition_count_idle():
    a = assign(4, ["c1", "c2", "c3", "c4", "c5", "c6"])
    assert sum(1 for v in a.values() if not v) == 2
    rows = throughput_table(12, [8, 12, 24], 100)
    assert [r["sustainable_msgs_per_s"] for r in rows] == [600, 1200, 1200]


def test_an_eager_rebalance_pauses_every_partition_and_a_cooperative_one_only_the_moved_ones():
    eager, coop = ConsumerGroup(6, "eager", 5), ConsumerGroup(6, "cooperative", 5)
    for g in (eager, coop):
        g.set_members(["a", "b"], 0)
        moved = g.set_members(["a", "b", "c"], 100)
        assert moved == 4
    assert sum(not eager.working(p, 101) for p in range(6)) == 6
    assert sum(not coop.working(p, 101) for p in range(6)) == 4


def test_consumers_above_the_partition_count_add_cost_but_no_throughput():
    small = simulate(GroupConfig("a", partitions=4, max_consumers=4, base_rate=200, horizon_s=1200, initial=2))
    big = simulate(GroupConfig("b", partitions=4, max_consumers=8, base_rate=200, horizon_s=1200, initial=2))
    assert big["idle_consumer_hours"] > 0 and small["idle_consumer_hours"] == 0
    assert big["processed"] <= small["processed"] + 1
