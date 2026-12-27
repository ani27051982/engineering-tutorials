"""Unit: load generators (coordinated omission, open vs closed), fan-out, hedged and tied requests.

Author: Animesh Kumar Dubey
"""

import pytest

from latency.examples import coordinated_omission
from latency.histogram import LogLinearHistogram
from latency.loadgen import ServerModel, max_in_system, run_closed_schedule, run_closed_users, run_open, summarise
from latency.simulation import run_config
from latency.tail import ClusterModel, leaf_quantile_for_root, p_any_slow, simulate_cluster, simulate_fanout

pytestmark = pytest.mark.unit

STALL = ServerModel(workers=1, base_ms=1.0, extra_ms=0.8, stalls=[(20_000.0, 2_000.0)])


def test_a_stall_delays_work_in_service_and_work_that_would_start_during_it():
    s = ServerModel(stalls=[(100.0, 50.0)])
    assert s.finish_time(90.0, 20.0) == 160.0  # in service when the stall starts: 50 ms later
    assert s.finish_time(120.0, 5.0) == 155.0  # would start during it: starts at 150
    assert s.finish_time(200.0, 5.0) == 205.0


def test_closed_loop_that_waits_hides_the_stall():
    reqs = run_closed_schedule(STALL, 1, 100, 40_000, seed=1, catch_up=False)
    s = summarise([r.measured_ms for r in reqs], 40_000)
    assert s["max_ms"] > 1_900 and s["p99_ms"] < 10
    assert len(reqs) < 4_000 - 150  # the stall swallowed about 199 requests


def test_measuring_from_the_intended_start_shows_the_stall():
    reqs = run_closed_schedule(STALL, 1, 100, 40_000, seed=1, catch_up=True)
    assert len(reqs) == 4_000
    assert summarise([r.measured_ms for r in reqs], 40_000)["p99_ms"] < 10
    assert summarise([r.corrected_ms for r in reqs], 40_000)["p99_ms"] > 1_000


def test_record_corrected_recovers_the_stall_from_the_waiting_loop():
    reqs = run_closed_schedule(STALL, 1, 100, 40_000, seed=1, catch_up=False)
    h = LogLinearHistogram(2)
    for r in reqs:
        h.record_corrected(round(r.measured_ms * 1000), 10_000)
    assert 3_990 <= h.total <= 4_010 and h.value_at_quantile(0.99) > 500_000


def test_open_loop_sees_the_stall_as_users_would():
    reqs = run_open(STALL, 100, 40_000, seed=1, poisson=False)
    assert summarise([r.corrected_ms for r in reqs], 40_000)["p99_ms"] > 1_000


def test_open_overload_builds_a_queue_closed_cannot():
    mm1 = ServerModel(workers=1, base_ms=0.0, extra_ms=1.0)
    o = run_open(mm1, 1_100, 10_000, seed=2)
    c = run_closed_users(mm1, 56, 50.0, 10_000, seed=2)
    assert max_in_system(o) > 500 and max_in_system(c) <= 56
    assert summarise([r.corrected_ms for r in c], 10_000)["throughput_per_s"] < 1_000


def test_an_overloaded_open_system_does_not_deliver_what_is_offered():
    row = next(r for r in coordinated_omission()["open_vs_closed"]["rows"] if r["offered_per_s"] == 1_100)
    assert 980 < row["open"]["throughput_per_s"] < 1_020  # one worker, 1 ms each: about 1,000/s, not 1,100
    assert row["closed"]["throughput_per_s"] < row["open"]["throughput_per_s"]


def test_load_test_throughput_leaves_out_the_answers_it_counts_as_errors():
    row, reqs = run_config("closed loop, from intended start", seed=71)
    assert row["errors"] > 1_900
    assert row["throughput_per_s"] == pytest.approx((len(reqs) - row["errors"]) / 30)


def test_fanout_math():
    assert p_any_slow(1) == pytest.approx(0.01)
    assert p_any_slow(100) == pytest.approx(0.634, abs=0.001)
    assert leaf_quantile_for_root(10) == pytest.approx(0.999, abs=1e-4)


def test_fanout_simulation_matches_one_minus_099_to_the_n():
    sim = simulate_fanout(20, 3_000, seed=4)
    assert sim["share_of_roots_slow"] == pytest.approx(sim["predicted_share_of_roots_slow"], abs=0.03)
    assert sim["root_p50_ms"] > sim["leaf_p50_ms"]


@pytest.fixture(scope="module")
def cluster_runs():
    m = ClusterModel()
    rate = m.rate_for_utilisation(0.5)
    base = simulate_cluster(m, rate, 3_000, seed=8, quantiles=(0.9,))
    return {
        "none": base,
        "hedged": simulate_cluster(m, rate, 3_000, seed=8, policy="hedged", hedge_after_ms=base["extra_quantiles"][0.9]),
        "tied": simulate_cluster(m, rate, 3_000, seed=8, policy="tied"),
    }


def test_hedging_cuts_the_tail_for_a_few_percent_more_work(cluster_runs):
    none, hedged = cluster_runs["none"], cluster_runs["hedged"]
    assert hedged["p99_ms"] < 0.8 * none["p99_ms"]
    assert hedged["copies_sent_per_request"] < 1.15 and hedged["extra_work"] < 0.05


def test_tied_requests_race_the_queues(cluster_runs):
    none, tied = cluster_runs["none"], cluster_runs["tied"]
    assert tied["p50_ms"] < none["p50_ms"] and tied["p99_ms"] < 0.7 * none["p99_ms"]
    assert tied["copies_sent_per_request"] == 2.0 and 0 < tied["extra_work"] < 0.5


def test_every_request_is_answered_once_whatever_the_policy(cluster_runs):
    n = {r["requests"] for r in cluster_runs.values()}
    assert len(n) == 1


def test_unknown_policy_is_refused():
    with pytest.raises(ValueError):
        simulate_cluster(ClusterModel(), 100, 100, seed=1, policy="both")
