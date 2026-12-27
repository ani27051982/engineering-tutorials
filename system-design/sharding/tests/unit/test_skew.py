"""Unit tests for example 10: shard-key choice under a celebrity tenant.

Author: Animesh Kumar Dubey
"""

import pytest

from sharding.skew import key_for, shard_key_comparison, tenant_requests, zipf_cdf

pytestmark = pytest.mark.unit


@pytest.fixture(scope="module")
def rows():
    return {r["strategy"]: r for r in shard_key_comparison(requests=20_000)}


def test_workload_has_the_requested_celebrity_share():
    reqs = tenant_requests(20_000, celebrity_share=0.25, seed=1)
    share = sum(1 for t, _ in reqs if t == 0) / len(reqs)
    assert 0.24 < share < 0.26
    assert zipf_cdf(3, 1.0)[-1] == pytest.approx(1.0)


def test_tenant_key_concentrates_the_celebrity_and_no_split_helps(rows):
    row = rows["tenant_id"]
    assert row["max_over_mean"] > 2.0 and row["hottest_share"] > 0.25
    assert row["shards_per_tenant_query"] == 1 and row["hot_split_helps"] is False


def test_compound_key_spreads_but_fans_out(rows):
    row = rows["tenant_id+user_id"]
    assert row["max_over_mean"] < 1.1 and row["shards_per_tenant_query"] == 8


def test_salting_only_the_celebrity_keeps_single_shard_queries(rows):
    salted, plain = rows["tenant_id, celebrity salted"], rows["tenant_id"]
    assert salted["max_over_mean"] < plain["max_over_mean"] - 0.5
    assert salted["shards_per_tenant_query"] == 1
    assert salted["shards_per_celebrity_query"] == 7  # the price: 16 salts lie on 7 of the 8 shards


def test_monotonic_range_key_sends_everything_to_one_shard(rows):
    row = rows["created_at (range)"]
    assert row["hottest_share"] == 1.0 and row["hottest_shard"] == "s7"
    assert row["hot_split_helps"] is False  # the next rows are newer than the new split point, too


def test_key_for_rejects_unknown_strategy():
    assert key_for("tenant_id", 3, 9) == "{t3}:u9"
    with pytest.raises(ValueError):
        key_for("nope", 1, 1)
