"""Unit tests for the virtual-clock load simulation, on a short run (the full run is a golden file).

Author: Animesh Kumar Dubey
"""

import pytest

from autocomplete.simulation import LATENCY_CONFIGS, run_all, sessions

pytestmark = pytest.mark.unit


@pytest.fixture(scope="module")
def short_run():
    return run_all(scale=0.1)


def test_same_seed_same_numbers(short_run):
    assert run_all(scale=0.1) == short_run


def test_sessions_are_mostly_everyday_queries_with_a_long_tail_and_typos():
    s = sessions(seed=1, searches_per_s=200, total_s=10)
    kinds = {k: sum(x["kind"] == k for x in s) / len(s) for k in ("everyday", "long tail", "typo")}
    assert kinds["everyday"] > 0.8 and 0.05 < kinds["long tail"] < 0.15 and 0.02 < kinds["typo"] < 0.08
    assert all(x["keys"] == sorted(x["keys"]) for x in s[:50])  # keystrokes in time order


def test_every_latency_config_reports_percentiles_in_order(short_run):
    assert [r["config"]["name"] for r in short_run["latency"]] == [c.name for c in LATENCY_CONFIGS]
    for r in short_run["latency"]:
        lat = r["latency_ms"]
        assert 0 < lat["p50"] <= lat["p95"] <= lat["p99"] <= lat["p999"]
        assert r["requests_per_s"] > 0 and len(r["shard_qps"]) == r["config"]["shards"]


def test_edge_cache_takes_load_off_the_origin_and_hedging_cuts_the_tail(short_run):
    by = {r["config"]["name"]: r for r in short_run["latency"]}
    plain, cached = by["4 shards, no edge cache"], by["4 shards, edge cache"]
    assert plain["edge_hit_ratio"] == 0 and cached["edge_hit_ratio"] > 0.3
    assert cached["origin_per_s"] < plain["origin_per_s"]
    hedged = by["16 shards, edge cache, hedging"]
    assert hedged["origin_latency_ms"]["p99"] < by["16 shards, edge cache"]["origin_latency_ms"]["p99"]
    assert 0 < hedged["hedged_pct"] <= 6  # the 5% budget plus the small burst allowance


def test_each_client_policy_sends_fewer_requests(short_run):
    per = [r["per_search"] for r in short_run["client"]]
    assert per == sorted(per, reverse=True) and per[0] > 2 * per[-1]


def test_traffic_layouts_never_scatter_much_and_score_layouts_do(short_run):
    layouts = short_run["partitioning"]["layouts"]
    for shards in layouts.values():
        assert shards["balanced by traffic"]["scatter_pct"] < 1
        assert shards["balanced by score"]["scatter_pct"] > 10
        assert shards["balanced by traffic"]["skew_x100"] < shards["equal letters"]["skew_x100"]


def test_trending_shows_a_burst_long_before_a_rebuild(short_run):
    rebuild_only, trending, _ = short_run["freshness"]
    assert trending["shown_pct"] > rebuild_only["shown_pct"]
    assert trending["first_seen_s"]["4+"] is not None and trending["first_seen_s"]["4+"] < 60
