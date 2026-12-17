"""Unit tests for the TinyLFU admission policy and its count-min sketch.

Author: Animesh Kumar Dubey
"""

import pytest

from caching import LRUCache
from caching.tinylfu import CountMinSketch, TinyLFUCache, stable_hash64

pytestmark = pytest.mark.unit


def test_sketch_never_underestimates_and_caps_at_15():
    sketch = CountMinSketch(width=64, depth=4)
    true = {f"k{i}": i % 20 for i in range(200)}
    for key, n in true.items():
        for _ in range(n):
            sketch.increment(key)
    for key, n in true.items():
        assert sketch.estimate(key) >= min(n, 15)
    assert max(sketch.estimate(k) for k in true) == 15


def test_sketch_width_rounds_up_to_power_of_two():
    assert CountMinSketch(100).width == 128
    assert CountMinSketch(128).width == 128


def test_sketch_halves_counters_after_sample_size():
    sketch = CountMinSketch(width=1024, depth=4, sample_size=10)
    for _ in range(9):
        sketch.increment("hot")
    assert sketch.estimate("hot") == 9 and sketch.resets == 0
    sketch.increment("hot")  # 10th addition triggers the halving
    assert sketch.resets == 1 and sketch.estimate("hot") == 5


def test_one_hit_wonder_is_not_admitted_over_a_popular_key():
    cache = TinyLFUCache(2)
    for key in ("a", "b"):
        for _ in range(3):
            cache.get(key)
        cache.put(key, key)
    assert cache.get("new") is None
    cache.put("new", "x")  # seen once, loses against "a" (seen 4 times)
    assert "new" not in cache and set(cache.keys()) == {"a", "b"}
    assert cache.rejected == 1 and cache.admitted == 0


def test_candidate_more_popular_than_victim_is_admitted():
    cache = TinyLFUCache(2)
    cache.put("a", 1)
    cache.put("b", 2)
    for _ in range(3):
        cache.get("c")
    cache.put("c", 3)  # c (3) beats the LRU victim a (0)
    assert "c" in cache and "a" not in cache and cache.admitted == 1


def test_scan_does_not_flush_tinylfu_but_flushes_lru():
    hot = [f"h{i}" for i in range(10)]
    caches = {"lru": LRUCache(10), "tinylfu": TinyLFUCache(10)}
    for cache in caches.values():
        for _ in range(5):
            for k in hot:
                if cache.get(k) is None:
                    cache.put(k, k)
        for i in range(100):  # a scan of 100 one-off keys
            if cache.get(f"scan{i}") is None:
                cache.put(f"scan{i}", i)
    assert not any(k in caches["lru"] for k in hot)
    assert all(k in caches["tinylfu"] for k in hot)


def test_window_variant_lets_new_keys_in_through_the_window():
    cache = TinyLFUCache(100, window_fraction=0.01)
    assert cache.window_capacity == 1 and cache.main_capacity == 99
    cache.put("x", 1)
    assert cache.get("x") == 1 and cache.peek("x") == 1
    assert cache.delete("x") and not cache.delete("x")


def test_stable_hash_is_fixed():
    assert stable_hash64("k1") == stable_hash64("k1") != stable_hash64("k2")
    assert stable_hash64(("tuple", 1)) == stable_hash64(("tuple", 1))


def test_rejects_bad_arguments():
    with pytest.raises(ValueError):
        TinyLFUCache(0)
    with pytest.raises(ValueError):
        TinyLFUCache(10, window_fraction=1.0)
    with pytest.raises(ValueError):
        CountMinSketch(0)
