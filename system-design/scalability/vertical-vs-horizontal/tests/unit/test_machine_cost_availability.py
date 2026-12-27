"""Unit tests for the machine capacity model, the cost model and the availability arithmetic.

Author: Animesh Kumar Dubey
"""

import pytest

from scaling.availability import (active_standby, downtime_minutes_per_year, n_plus_k, nines, p_at_most_down,
                                  series, single_box, summary)
from scaling.cost import (PRICE_TABLE, advise, app_capacity, capacity_plan, instance, plan_horizontal,
                          plan_vertical, price_cliff)
from scaling.machine import Workload, capacity, zipf_hit_rate

pytestmark = pytest.mark.unit


def test_price_table_is_illustrative_and_has_a_cliff():
    cliff = price_cliff()
    flat = [r["x_small_box_price"] for r in cliff if r["family"] == "general purpose"]
    assert set(flat) == {1.0}  # general purpose: a flat price per vCPU
    assert max(r["x_small_box_price"] for r in cliff) > 2.0  # the largest sizes cost more per vCPU
    with pytest.raises(KeyError):
        instance("does-not-exist")
    assert instance("gp.xlarge").vcpus == 4


def test_capacity_names_a_bottleneck_and_more_memory_raises_the_hit_rate():
    small = capacity(instance("gp.large"))
    big = capacity(instance("gp.16xlarge"))
    assert small["bottleneck"] in {"cores", "disk", "network"}
    assert big["cache_hit_rate"] > small["cache_hit_rate"]
    assert small["capacity_per_s"] == min(small["limits_per_s"].values())
    assert zipf_hit_rate(0, 1000, 0.9) == 0.0
    assert zipf_hit_rate(1000, 1000, 0.9) == pytest.approx(1.0)
    assert capacity(instance("gp.large"), Workload(write_share=0.5))["limits_per_s"]["disk"] < \
        small["limits_per_s"]["disk"]


def test_plans_at_small_and_large_load():
    v_small, h_small = plan_vertical(2_000), plan_horizontal(2_000)
    assert v_small["possible"] and h_small["possible"]
    assert v_small["usd_per_month"] < h_small["usd_per_month"]
    assert plan_vertical(120_000)["possible"] is False
    h = plan_horizontal(120_000)
    assert h["possible"] and h["capacity_after_one_failure"] > 0.9
    assert advise(120_000)["choice"] == "horizontal"
    assert advise(40_000)["choice"] == "horizontal"
    assert advise(1_000, needs_ha=False)["choice"] == "vertical"
    assert "global lock" in advise(10_000, global_lock=True)["reasons"][0]


def test_horizontal_plan_keeps_headroom_for_one_node_loss():
    plan = plan_horizontal(30_000)
    per_node = app_capacity(instance("gp.xlarge"))
    surviving = (plan["app_nodes"] - 1) * per_node
    assert surviving * 0.6 >= 30_000 * 0.999


def test_capacity_plan_numbers_hang_together():
    plan = capacity_plan()
    assert plan["average_per_s"] == round(2e9 / 86_400)
    assert plan["peak_per_s"] == pytest.approx(3 * plan["average_per_s"], abs=1)
    assert plan["app_nodes_survive_one_zone"] >= plan["app_nodes_at_peak"] * 1.5 - 1
    assert plan["shards"] & (plan["shards"] - 1) == 0  # a power of two
    assert plan["primary_cores_for_writes"] > 8 * 0.6 and plan["shards"] > 1  # writes outgrow one primary


def test_availability_arithmetic():
    assert nines(0.999) == pytest.approx(3.0)
    assert downtime_minutes_per_year(0.999) == pytest.approx(525.6)
    assert single_box() < active_standby() < 1.0
    assert series(0.99, 0.99) == pytest.approx(0.9801)
    assert p_at_most_down(3, 3, 0.5) == pytest.approx(1.0)
    assert p_at_most_down(2, 0, 0.1) == pytest.approx(0.81)
    eight = n_plus_k(8, 1)
    assert eight["nodes"] == 9 and eight["availability"] > active_standby()
    assert n_plus_k(8, 2)["lost_to_shortfall"] < eight["lost_to_shortfall"]
    rows = summary()
    assert rows[0]["nines"] < rows[1]["nines"]
    assert rows[3]["nines"] > 6


def test_a_costlier_order_can_still_make_the_disk_the_limit():
    box = instance("gp.4xlarge")
    assert capacity(box, Workload(write_share=0.5))["bottleneck"] == "cores"
    assert capacity(box, Workload(write_share=0.5, iops_per_order=4))["bottleneck"] == "disk"
