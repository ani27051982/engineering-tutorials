"""Unit tests: last-room strategies, the overbooking maths and the channel-manager simulation.

Author: Animesh Kumar Dubey
"""

import pytest

from hotel import channels, contention, overbooking

pytestmark = pytest.mark.unit


@pytest.mark.parametrize("strategy", ["optimistic", "conditional", "pessimistic"])
def test_safe_strategies_never_oversell_under_contention(strategy):
    r = contention.run(strategy, 50, 10, 20.0)
    assert (r["booked"], r["oversold"], r["lost_updates"]) == (10, 0, 0)


def test_read_then_blind_write_loses_updates():
    r = contention.run("no lock", 50, 10, 20.0)
    assert r["oversold"] > 0 and r["lost_updates"] > 0


def test_conditional_update_needs_one_round_trip_per_guest_and_optimistic_retries():
    cond = contention.run("conditional", 50, 10, 20.0)
    opt = contention.run("optimistic", 50, 10, 20.0)
    pes = contention.run("pessimistic", 50, 10, 20.0)
    assert cond["round_trips"] == 50 and opt["conflicts"] > 0
    assert cond["latency_ms"]["p99"] < pes["latency_ms"]["p99"] < opt["latency_ms"]["p99"]


def test_contention_runs_are_deterministic():
    assert contention.run("optimistic", 30, 5, 10.0) == contention.run("optimistic", 30, 5, 10.0)


def test_binomial_pmf_sums_to_one_and_no_allowance_means_no_walks():
    assert sum(overbooking.binomial_pmf(100, 0.08)) == pytest.approx(1.0)
    x = overbooking.expected_night(100, 100, 0.08, 18_000, 45_000)
    assert x["expected_walks"] == 0 and x["expected_empty_rooms"] == pytest.approx(8.0)


def test_recommended_allowance_shrinks_when_walks_cost_more():
    cheap = overbooking.recommend(100, 0.08, 18_000, 27_000)
    dear = overbooking.recommend(100, 0.08, 18_000, 90_000)
    assert cheap["allowance"] > dear["allowance"] > 0


def test_monte_carlo_sells_through_the_store_and_the_check_refuses_one_more():
    mc = overbooking.monte_carlo_through_store(100, 8, 0.08, 18_000, 45_000, nights=500, seed=1)
    assert mc["sold"] == 108 and "CHECK" in mc["raw_increment_after_full_refused_by"]


def test_ota_lag_widens_the_oversell_window_and_central_holds_close_it():
    def setup(name, mode, lags):
        return channels.ChannelSetup(name, mode, sync_lag_s=lags, rate_per_s=1.2)
    fast = channels.run(setup("a", "free_sale", {"ota_a": 1.0, "ota_b": 1.0}))
    slow = channels.run(setup("b", "free_sale", {"ota_a": 5.0, "ota_b": 30.0}))
    central = channels.run(setup("c", "central_holds", {"ota_a": 5.0, "ota_b": 30.0}))
    assert fast["walked"] < slow["walked"] and central["walked"] == 0
    late = channels.run(setup("d", "free_sale", {"ota_a": 30.0, "ota_b": 120.0}))
    assert late["oversell_window_s"]["ota_b"] == round(120.0 - late["sold_out_at_s"], 2)  # not beyond the last request
    assert central["sync_calls"] > 0 and all(r["inventory_over_allowance"] == 0 for r in (fast, slow, central))


def test_allotments_never_walk_but_strand_rooms_when_demand_shifts():
    r = channels.run(channels.ChannelSetup("x", "allotments", rate_per_s=1.2,
                                           demand_share={"direct": 0.2, "ota_a": 0.6, "ota_b": 0.2}))
    assert r["walked"] == 0 and r["unsold_rooms"] > 0 and r["turned_away_with_rooms_left"] > 0
