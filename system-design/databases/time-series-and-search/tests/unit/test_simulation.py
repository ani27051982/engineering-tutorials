"""Unit tests for the virtual-clock simulation: the properties the load-test tables must show.

Small workloads, so the whole file runs in a few seconds.

Author: Animesh Kumar Dubey
"""

from dataclasses import replace

import pytest

from stores.simulation import MetricsWorkload, SearchWorkload, run_metrics, run_search

pytestmark = pytest.mark.unit

MW = replace(MetricsWorkload(), services=10, pods_per_service=20, new_user_series=1_500, per_metric_limit=1_000,
             max_query_series=3_000)
SW = replace(SearchWorkload(), preload_docs=1_500, duration_ms=6_000, docs_per_s=100.0)


@pytest.fixture(scope="module")
def ts_rows():
    no_limit = run_metrics("no limit", None, MW)
    limit = run_metrics("limit", MW.per_metric_limit, MW)
    return {r["phase"]: r for r in no_limit}, limit[0]


def test_steady_state_ingests_one_point_per_series_per_interval(ts_rows):
    rows, _ = ts_rows
    steady = rows["steady, before the explosion"]
    assert steady["ingest_points_per_s"] == MW.series * 1000 // MW.interval_ms
    assert steady["active_series"] == MW.series and steady["refused_points_per_s"] == 0
    assert 400 < steady["bytes_per_series"] < 1_200


def test_a_cardinality_explosion_grows_memory_and_the_limit_caps_it(ts_rows):
    rows, limited = ts_rows
    steady, boom = rows["steady, before the explosion"], rows["no limit"]
    assert boom["active_series"] > steady["active_series"] and boom["head_memory_mb"] > steady["head_memory_mb"]
    assert limited["active_series"] < boom["active_series"] and limited["refused_points_per_s"] > 0
    assert limited["head_memory_mb"] < boom["head_memory_mb"]


def test_series_hash_sharding_stays_balanced(ts_rows):
    rows, _ = ts_rows
    assert all(r["series_per_shard_max_over_mean"] < 1.2 for r in rows.values())


@pytest.fixture(scope="module")
def search_rows():
    return {name: run_search(name, n, refresh, SW) for name, n, refresh in
            (("1", 1, 1_000), ("4", 4, 1_000), ("16", 16, 1_000), ("4 slow refresh", 4, 30_000))}


def test_fan_out_is_one_request_per_shard(search_rows):
    for name, shards in (("1", 1), ("4", 4), ("16", 16)):
        assert search_rows[name]["shard_requests_per_query"] == shards


def test_freshness_lag_follows_the_refresh_interval(search_rows):
    fast, slow = search_rows["4"], search_rows["4 slow refresh"]
    assert fast["freshness_lag_ms"]["max"] <= 1_000
    assert slow["freshness_lag_ms"]["mean"] > 10 * fast["freshness_lag_ms"]["mean"]
    assert slow["segments_per_shard"] < fast["segments_per_shard"]


def test_more_shards_means_more_refreshes_and_a_worse_tail(search_rows):
    one, sixteen = search_rows["1"], search_rows["16"]
    assert sixteen["refreshes_per_s"] > 10 * one["refreshes_per_s"]
    assert sixteen["queries_over_50ms"] >= one["queries_over_50ms"]
    assert sixteen["query_ms"]["p99"] >= one["query_ms"]["p99"]


def test_the_refresh_rate_is_one_per_copy_and_interval(search_rows):
    """The bulk load's own refresh and the one after the run were counted, which made 30 s look four times busier."""
    for name, shards in (("1", 1), ("4", 4), ("16", 16)):
        assert search_rows[name]["refreshes_per_s"] == 2 * shards  # a primary and a replica
    assert search_rows["4 slow refresh"]["refreshes_per_s"] == 0  # nothing is due inside this 6 s run


def test_the_simulation_is_deterministic():
    assert run_search("x", 4, 1_000, SW) == run_search("x", 4, 1_000, SW)
