"""Unit tests for cache sizing: working set, Mattson stack distances, memory per entry.

Author: Animesh Kumar Dubey
"""

import pytest

from caching import LRUCache
from caching import sizing
from caching.workload import ZipfKeys, zipf_trace

pytestmark = pytest.mark.unit


def test_stack_distances_by_hand():
    #            a     b     a  c     b  b
    assert sizing.stack_distances(list("abacbb")) == [None, None, 2, None, 3, 1]


def test_mattson_curve_equals_simulated_lru_at_every_size():
    trace = zipf_trace(4_000, 600, 0.9, seed=3)
    sizes = [1, 5, 20, 50, 100, 300]
    curve = sizing.lru_hit_ratio_curve(trace, sizes)
    for size in sizes:
        simulated = sizing.simulated_hit_ratio(trace, lambda s=size: LRUCache(s))
        assert curve[size] == pytest.approx(simulated)


def test_hit_ratio_curve_grows_with_size():
    curve = sizing.lru_hit_ratio_curve(zipf_trace(5_000, 1_000, seed=4), [10, 100, 1000])
    assert curve[10] < curve[100] < curve[1000]
    assert sizing.lru_hit_ratio_curve([], [10]) == {10: 0.0}


def test_working_set_and_hot_keys():
    trace = ["a", "a", "a", "b", "b", "c", "d", "a"]
    assert sizing.working_set_sizes(trace, 4) == [2, 4]
    assert sizing.keys_for_share(trace, 0.5) == 1  # "a" alone has 4 of 8
    assert sizing.keys_for_share(trace, 1.0) == 4


def test_size_for_target_interpolates_in_log_size():
    curve = {100: 0.4, 200: 0.5, 400: 0.6}
    assert sizing.size_for_target(curve, 0.5) == 200
    assert sizing.size_for_target(curve, 0.3) == 100
    assert 200 < sizing.size_for_target(curve, 0.55) < 300  # geometric midpoint ~283
    assert sizing.size_for_target(curve, 0.9) is None
    assert sizing.gain_per_doubling(curve) == pytest.approx([0.1, 0.1])


def test_memory_per_entry_models():
    # Within 4 bytes of what INFO memory of a real Redis 7.0.15 gives per entry
    # (200,000 keys of 16 bytes with a TTL): 165, 245, 1157, 1413, 2693.
    measured = {20: 165, 100: 245, 1000: 1157, 1024: 1413, 2048: 2693}
    model = {size: sizing.redis_entry_bytes(16, size) for size in measured}
    assert model == {20: 168, 100: 248, 1000: 1160, 1024: 1416, 2048: 2696}
    assert all(abs(model[size] - real) <= 4 for size, real in measured.items())
    assert [sizing.jemalloc_bytes(n) for n in (1, 9, 17, 128, 129, 1024, 1025, 1281)] == [
        8, 16, 32, 128, 160, 1024, 1280, 1536]
    classes = sizing.memcached_slab_classes()
    assert classes[0] == 96 and classes[1] == 120 and all(c % 8 == 0 for c in classes)
    chunk = sizing.memcached_entry_bytes(16, 1024)
    assert chunk in classes and chunk >= 56 + 16 + 1024
    assert sizing.cache_memory_bytes(1000, 1000, headroom=0.25) == 1_250_000


def test_zipf_top_share_matches_trace():
    keys = ZipfKeys(1_000, 1.0, seed=9)
    trace = [keys.rank() for _ in range(20_000)]
    observed = sum(1 for r in trace if r < 10) / len(trace)
    assert observed == pytest.approx(keys.top_share(10), abs=0.02)
