"""Unit tests for the virtual-clock load simulation (small, fast configurations).

Author: Animesh Kumar Dubey
"""

import pytest

from caching.simulation import SimConfig, simulate

pytestmark = pytest.mark.unit

SMALL = dict(qps=20_000, warmup_s=0.5, duration_s=1.0, keys=5_000)


def test_same_config_gives_identical_numbers():
    cfg = SimConfig("a", cache_entries=250, **SMALL)
    assert simulate(cfg) == simulate(cfg)


def test_cache_cuts_database_load_and_errors():
    none = simulate(SimConfig("none", policy="none", **SMALL))
    lru = simulate(SimConfig("lru", policy="lru", cache_entries=1_000, **SMALL))
    assert none["hit_ratio"] == 0 and none["error_rate"] > 0.2  # 20k req/s vs ~12.8k DB capacity
    assert lru["hit_ratio"] > 0.6 and lru["error_rate"] == 0
    assert lru["db_qps"] < none["db_qps"] * 0.4
    assert lru["latency_ms"]["p50"] < 1 < none["latency_ms"]["p50"]


def test_counts_add_up():
    r = simulate(SimConfig("x", cache_entries=500, **SMALL))
    assert r["requests"] == pytest.approx(20_000, rel=0.05)
    misses = r["requests"] * (1 - r["hit_ratio"])
    assert r["db_qps"] * 1.0 == pytest.approx(misses, abs=5)  # no retries: one query per miss
    lat = r["latency_ms"]
    assert lat["p50"] <= lat["p95"] <= lat["p99"]


def test_node_loss_spikes_database_then_recovers_partly():
    r = simulate(SimConfig("loss", cache_entries=2_000, shards=4, fail_node_at_s=0.5, window_s=0.25, **SMALL))
    w = r["windows"]
    assert r["failed_node"] == "cache-3"
    assert w[2]["db_qps"] > w[1]["db_qps"] * 1.15  # right after the crash
    assert w[3]["db_qps"] < w[2]["db_qps"]  # new owners warm up


def test_cold_cache_warms_up_because_the_database_keeps_answering():
    """The load test's 10,000-entry LRU, started empty. Two shards with a loss
    just before the end, because only a node-loss run reports its windows."""
    r = simulate(SimConfig("cold", cache_entries=10_000, shards=2, fail_node_at_s=1.24, warmup_s=0.0,
                           duration_s=1.25, window_s=0.25))
    first, second, *_, last = r["windows"][:4]
    assert first["error_rate"] == pytest.approx(0.082, abs=0.001) and second["error_rate"] < 0.01
    assert last["error_rate"] == 0
    assert first["hit_ratio"] == pytest.approx(0.528, abs=0.001) and last["hit_ratio"] > 0.78


def test_retries_help_with_headroom_and_storm_when_saturated_unless_budgeted():
    base = dict(SMALL, qps=40_000, db_failure_rate=0.05)
    roomy = dict(base, cache_entries=1_000)
    tight = dict(base, cache_entries=150)
    no_retry = simulate(SimConfig("a", **roomy))
    retry = simulate(SimConfig("b", retries=2, **roomy))
    assert retry["error_rate"] < no_retry["error_rate"]
    storm = simulate(SimConfig("c", retries=2, **tight))
    calm = simulate(SimConfig("d", **tight))
    budget = simulate(SimConfig("e", retries=2, retry_budget=0.1, **tight))
    assert storm["db_qps"] > calm["db_qps"] * 1.4
    assert budget["db_qps"] < calm["db_qps"] * 1.2
