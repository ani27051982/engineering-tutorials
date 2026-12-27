"""Unit: queueing formulas against simulation, Little's law, the USL fit, capacity plans and burn rates.

Author: Animesh Kumar Dubey
"""

import math

import pytest

from latency.capacity import (
    MULTIWINDOW,
    Forecast,
    Incident,
    alert_report,
    burn_rate,
    error_budget,
    error_series,
    evaluate_policy,
    per_instance_capacity,
    plan,
)
from latency.queueing import (
    erlang_c,
    fit_usl,
    max_arrival_rate_for_slo,
    mmc,
    mmc_response_quantile,
    mmc_wait_quantile,
    simulate_contended_service,
    simulate_mmc,
    usl_peak,
    usl_throughput,
)

pytestmark = pytest.mark.unit


def test_erlang_c_known_values():
    assert erlang_c(1, 0.7) == pytest.approx(0.7)  # M/M/1: the chance to wait is the utilisation
    assert erlang_c(2, 1.0) == pytest.approx(1 / 3)
    assert erlang_c(4, 4.0) == 1.0 and erlang_c(4, 0.0) == 0.0
    with pytest.raises(ValueError):
        erlang_c(0, 1.0)


def test_mm1_response_is_service_over_one_minus_utilisation_and_p99_is_ln100_over_mu_minus_lambda():
    for rho in (0.5, 0.8, 0.95):
        m = mmc(rho, 1.0, 1)
        assert m["mean_response"] == pytest.approx(1 / (1 - rho))
        assert mmc_response_quantile(rho, 1.0, 1, 0.99) == pytest.approx(math.log(100) / (1 - rho), rel=1e-6)
    assert not mmc(1.0, 1.0, 1)["stable"] and mmc_response_quantile(1.2, 1.0, 1, 0.99) == math.inf


def test_mmc_wait_quantile_is_zero_when_few_arrivals_wait():
    assert mmc_wait_quantile(1.0, 1.0, 8, 0.99) == 0.0  # 12.5% busy: under 1% of arrivals wait
    assert mmc_wait_quantile(7.0, 1.0, 8, 0.99) > 0


@pytest.mark.parametrize("c,rho", [(1, 0.6), (1, 0.8), (8, 0.7), (8, 0.9)])
def test_mmc_formulas_match_the_simulation(c, rho):
    sim = simulate_mmc(rho * c, 1.0, c, 60_000, seed=5)
    m = mmc(rho * c, 1.0, c)
    assert sim["mean_response"] == pytest.approx(m["mean_response"], rel=0.12)
    assert sim["share_waited"] == pytest.approx(m["p_wait"], abs=0.04)


def test_littles_law_holds_in_the_simulation():
    sim = simulate_mmc(3.2, 1.0, 4, 60_000, seed=9)
    assert sim["mean_in_system_sampled"] == pytest.approx(sim["littles_law_rate_x_response"], rel=0.1)


def test_more_workers_can_run_hotter_for_the_same_tail():
    shares = [max_arrival_rate_for_slo(1.0, c, 0.99, 10.0) / c for c in (1, 2, 4, 8)]
    assert shares == sorted(shares) and shares[0] < 0.6 < 0.9 < shares[-1]
    assert max_arrival_rate_for_slo(1.0, 1, 0.99, 1.0) == 0.0  # even an idle server misses this SLO


def test_usl_fit_recovers_known_parameters():
    points = [(n, usl_throughput(n, 100.0, 0.05, 0.002)) for n in (1, 2, 4, 8, 16, 32, 64)]
    fit = fit_usl(points)
    assert fit["sigma"] == pytest.approx(0.05, abs=0.005)
    assert fit["kappa"] == pytest.approx(0.002, rel=0.05)
    assert fit["peak_concurrency"] == pytest.approx(usl_peak(0.05, 0.002), rel=0.05)
    assert usl_peak(0.1, 0.0) == math.inf


def test_contended_service_scales_then_falls():
    x = {n: simulate_contended_service(n, 5_000, seed=n)["throughput_per_s"] for n in (1, 8, 16, 64)}
    assert x[8] > 6 * x[1]
    assert x[64] < x[16]


def test_plan_chain_of_numbers():
    f = Forecast(current_peak_qps=1_000, monthly_growth=0.0, months=0, safety_factor=1.0, regions=3,
                 mean_service_ms=20.0, workers_per_instance=4, slo_latency_ms=120.0)
    p = plan(f)
    assert p["forecast_peak_qps"] == 1_000 and p["per_region_qps_in_failover"] == pytest.approx(500)
    cap = p["per_instance"]["capacity"]
    assert p["instances_per_region"] == math.ceil(500 / cap) + 1
    assert p["region_down_and_one_instance_down"]["p_latency_ms"] <= 120.0 + 1e-6
    assert p["naive_plan"]["p_latency_ms"] > 120.0


def test_per_instance_capacity_takes_the_lower_of_slo_and_load_test():
    slo_only = per_instance_capacity(Forecast())
    capped = per_instance_capacity(Forecast(load_test_max_per_instance=100.0))
    assert slo_only["limited_by"].startswith("latency")
    assert capped["capacity"] == pytest.approx(80.0) and capped["limited_by"].startswith("load test")


def test_one_region_cannot_survive_a_region_loss():
    with pytest.raises(ValueError):
        plan(Forecast(regions=1))


@pytest.mark.parametrize("q", [0, 1, 1.5, 99])
def test_a_quantile_outside_zero_to_one_is_refused(q):
    with pytest.raises(ValueError):
        mmc_response_quantile(0.5, 1.0, 1, q)
    with pytest.raises(ValueError):
        mmc_wait_quantile(0.5, 1.0, 1, q)


def test_the_failover_line_of_a_plan_loses_one_instance_whatever_the_spare():
    f = {"current_peak_qps": 500, "monthly_growth": 0.0, "months": 0, "safety_factor": 1.0}
    none = plan(Forecast(**f, spare_instances=0))
    assert none["instances_per_region"] == 2  # 250/s with a region down, 150/s each
    assert none["region_down_and_one_instance_down"] == {"per_instance_qps": 250.0, "utilisation": 1.25,
                                                         "p_latency_ms": math.inf}
    two = plan(Forecast(**f, spare_instances=2))
    assert two["region_down_and_one_instance_down"]["per_instance_qps"] == pytest.approx(250 / 3)
    # a plan that did not prepare for a region loss still shows what one would do
    unprepared = plan(Forecast(**f, survive_region_loss=False))
    assert unprepared["instances_per_region"] == 3
    assert unprepared["region_down_and_one_instance_down"]["per_instance_qps"] == pytest.approx(125)
    assert plan(Forecast(**f, regions=1, survive_region_loss=False))["region_down_and_one_instance_down"] is None
    tiny = plan(Forecast(**{**f, "current_peak_qps": 10}, spare_instances=0))
    assert tiny["region_down_and_one_instance_down"]["p_latency_ms"] == math.inf  # its only instance is the one lost


def test_an_slo_that_an_idle_instance_misses_is_named_as_such():
    with pytest.raises(ValueError, match="even an idle instance"):
        plan(Forecast(slo_latency_ms=10.0))


def test_error_budget_and_burn_rate():
    b = error_budget(0.999, 30, 1_000)
    assert b["full_outage_minutes"] == pytest.approx(43.2) and b["bad_requests"] == pytest.approx(43_200)
    assert burn_rate(0.0144, 0.999) == pytest.approx(14.4)


def test_multiwindow_pages_a_fast_burn_and_stops_soon_after():
    incidents = [Incident("fast", 4_400, 15, 0.30)]
    errors, totals = error_series(4_400 + 600, 1_000, 0.0, incidents, seed=1)
    fired = dict(evaluate_policy(errors, totals, 0.999, MULTIWINDOW))
    pages = [m for m, s in fired.items() if s == "page"]
    assert pages and min(pages) - 4_400 <= 3
    assert max(pages) - (4_400 + 15) <= 30  # the 30 min short window ends the page


def test_alert_report_counts_noise_episodes():
    incidents = [Incident("blip", 5_000, 4, 0.10)]
    errors, totals = error_series(6_000, 1_000, 0.0002, incidents, seed=5)
    rows = {r["policy"]: r for r in alert_report(errors, totals, 0.999, incidents)}
    assert rows["multi-window, multi-burn-rate"]["noise_episodes"] == 0
    assert rows["multi-window, multi-burn-rate"]["incidents"][0]["paged_after_min"] is None
    assert rows["error ratio above 0.1% over 5 min"]["incidents"][0]["paged_after_min"] == 0
