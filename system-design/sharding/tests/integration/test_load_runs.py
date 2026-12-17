"""Integration: both halves of ``make load-test`` in small form.

The real HTTP run checks correctness only (no errors, counts add up), never
speed. The simulation is checked for the qualitative results the README
explains; exact numbers are in the golden file.

Author: Animesh Kumar Dubey
"""

import pytest

from sharding.loadtest import http_load
from sharding.simulation import SimConfig, run

pytestmark = pytest.mark.integration


def test_real_http_load_has_no_errors_and_counts_add_up():
    result = http_load(clients=4, requests_per_client=100)
    assert result["errors"] == []
    assert result["completed"] == result["sent"] == result["server_counted"] == 400
    assert result["keys_stored"] == 200


def test_more_shards_lower_tail_latency():
    p99 = {n: run(SimConfig(f"{n}", n, duration_s=0.5))["p99_ms"] for n in (4, 8, 16)}
    assert p99[4] > p99[8] > p99[16]


def test_celebrity_overloads_one_shard_and_salting_fixes_it():
    skewed = run(SimConfig("skewed", 8, keys="skewed", duration_s=0.5))
    salted = run(SimConfig("salted", 8, keys="salted", duration_s=0.5))
    assert skewed["max_over_mean"] > 2 and salted["max_over_mean"] < 1.6
    assert skewed["p99_ms"] > 5 * salted["p99_ms"]


def test_online_split_under_load_completes_and_retries_absorb_the_freeze():
    no_retry = run(SimConfig("a", 8, reshard=True, retry_frozen=False))
    retry = run(SimConfig("b", 8, reshard=True, retry_frozen=True))
    for row in (no_retry, retry):
        assert row["reshard"]["phase"] == "done" and row["wrong_shard_redirects"] == 4
    assert no_retry["errors_by_reason"].get("frozen", 0) > retry["errors_by_reason"].get("frozen", 0)
    assert retry["frozen_retries"] > 0
