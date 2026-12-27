"""Unit tests for the virtual-clock simulation: the properties the load-test tables must show.

Author: Animesh Kumar Dubey
"""

from dataclasses import replace

import pytest

from hotkeys.simulation import READ_CONFIGS, Workload, run_counter, run_reads, top_key_share, zipf_cdf

pytestmark = pytest.mark.unit

SMALL = replace(Workload(), duration_ms=3_500, celebrity_start_ms=1_000)
CONFIGS = dict(READ_CONFIGS)


@pytest.fixture(scope="module")
def rows():
    return {name: run_reads(name, overrides, SMALL) for name, overrides in READ_CONFIGS}


def test_zipf_helpers():
    cdf = zipf_cdf(100, 1.0)
    assert cdf[-1] == pytest.approx(1.0) and cdf == sorted(cdf)
    assert top_key_share(1, 0.7) == 1.0 and 0.01 < top_key_share(20_000, 0.7) < 0.02


def test_no_mitigation_overloads_the_celebrity_node(rows):
    r = rows["no mitigation"]
    assert r["error_rate"] > 0.2 and r["busiest_utilisation"] > 3
    assert r["node_load_per_s"]["max_over_mean"] > 5


def test_every_mitigation_cuts_errors_by_more_than_ten_times(rows):
    base = rows["no mitigation"]["errors"]
    for name in ("near cache (500 ms TTL)", "key splitting (adaptive copies)", "near cache + key splitting",
                 "read replicas for the hot shard (7)"):
        assert rows[name]["errors"] * 10 < base, name
        assert rows[name]["busiest_utilisation"] < 1.0, name


def test_near_cache_staleness_is_bounded_by_its_ttl(rows):
    r = rows["near cache (500 ms TTL)"]
    assert r["stale_share"] > rows["key splitting (adaptive copies)"]["stale_share"]
    assert r["stale_ms"]["max"] <= 500 + 57  # TTL plus one fetch: 50 queued + 1 served + 1 network + 5 origin


def test_split_copies_spread_the_load_and_stay_fresh(rows):
    r = rows["key splitting (adaptive copies)"]
    assert r["copies"] >= 8 and r["node_load_per_s"]["max_over_mean"] < 2
    assert r["stale_ms"]["max"] < 100


def test_detection_happens_within_two_evaluation_intervals(rows):
    assert all(r["detected_after_ms"] <= 200 for r in rows.values())


def test_simulation_is_deterministic():
    name, overrides = READ_CONFIGS[2]
    assert run_reads(name, overrides, SMALL) == run_reads(name, overrides, SMALL)


def test_sharded_counter_loses_no_likes_and_one_counter_loses_most():
    one = run_counter("one", 1, duration_ms=1_000)
    many = run_counter("many", 16, duration_ms=1_000)
    assert one["loss_rate"] > 0.5 and one["busiest_utilisation"] > 3
    assert many["likes_lost"] == 0 and many["likes_counted"] == many["likes_sent"]
    assert many["count_behind"]["max"] <= 5_000 * 0.2 * 1.3  # at most one aggregation interval of likes
