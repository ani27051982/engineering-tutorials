"""Unit tests for the virtual-clock deployment model (small, fast runs).

Author: Animesh Kumar Dubey
"""

import pytest

from scaling.cluster import Failure, Setup, Traffic, cache_walk, run

pytestmark = pytest.mark.unit

SMALL = dict(warmup_requests=5_000)


def test_run_is_deterministic_and_light_load_meets_the_slo():
    setup = Setup("one box", 1, 8, 64, 5_000)
    a = run(setup, [(1_000, 300.0)], **SMALL)
    b = run(setup, [(1_000, 300.0)], **SMALL)
    assert a == b
    row = a[0]
    assert row["error_rate"] == 0.0
    assert row["latency_ms"]["p99"] < 25
    assert row["throughput_per_s"] == pytest.approx(1_000, rel=0.15)
    assert 0 < row["utilisation"]["app"] < 0.5


def test_overload_drops_requests_and_names_the_app_tier():
    setup = Setup("tiny", 1, 1, 64, 5_000)
    row = run(setup, [(4_000, 300.0)], **SMALL)[0]
    assert row["error_rate"] > 0.3
    assert row["bottleneck"] == "app"
    assert row["latency_ms"]["p99"] > 100


def test_round_robin_invalidates_every_node_and_hash_routing_one():
    rr = cache_walk(Setup("rr", 4, 4, routing="round_robin", cache_items=2_000), requests=5_000,
                    warmup_requests=5_000)
    ch = cache_walk(Setup("ch", 4, 4, routing="consistent_hash", cache_items=2_000), requests=5_000,
                    warmup_requests=5_000)
    assert rr["invalidations_per_write"] == 4.0
    assert ch["invalidations_per_write"] == 1.0
    assert ch["hit_rate"] > rr["hit_rate"]
    assert rr["copies_of_hottest_product"] >= 3 and ch["copies_of_hottest_product"] == 1


def test_a_crashed_node_with_retries_loses_no_requests():
    setup = Setup("h", 4, 4, 64, 2_000, "consistent_hash", replicas=1)
    rows = run(setup, [(2_000, 500.0)] * 2, Traffic(), failure=Failure(at_ms=500.0, node=1, detect_ms=200.0),
               **SMALL)
    assert rows[1]["retried"] > 0
    assert rows[1]["error_rate"] == 0.0


def test_a_crashed_single_box_fails_everything_until_failover():
    setup = Setup("v", 1, 8, 64, 2_000)
    rows = run(setup, [(1_000, 500.0)] * 3, Traffic(), failure=Failure(at_ms=500.0, failover_ms=500.0), **SMALL)
    assert rows[0]["error_rate"] < 0.01  # only the requests in flight at the crash
    assert rows[1]["error_rate"] > 0.9
    assert rows[2]["error_rate"] < 0.05
