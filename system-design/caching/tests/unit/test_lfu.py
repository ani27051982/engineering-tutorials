"""Unit tests for example 2, the O(1) LFU cache.

Author: Animesh Kumar Dubey
"""

import pytest

from caching import LFUCache

pytestmark = pytest.mark.unit


def test_evicts_least_frequently_used():
    cache = LFUCache(2)
    cache.put("a", 1)
    cache.put("b", 2)
    cache.get("a")
    cache.get("a")
    cache.get("b")
    cache.put("c", 3)  # b has 2 uses, a has 3: b goes
    assert "b" not in cache and "a" in cache and "c" in cache


def test_frequency_counts_gets_and_updates():
    cache = LFUCache(2)
    cache.put("a", 1)
    cache.get("a")
    cache.put("a", 2)
    assert cache.frequency("a") == 3
    assert cache.frequency("zzz") == 0


def test_new_key_is_first_victim_even_after_hot_keys():
    cache = LFUCache(2)
    cache.put("hot", 1)
    for _ in range(5):
        cache.get("hot")
    cache.put("x", 1)
    cache.put("y", 1)  # evicts x (count 1), not hot
    assert cache.keys() == ["y", "hot"]


def test_scan_does_not_flush_popular_entry():
    """The reason to choose LFU over LRU: a one-off scan cannot evict a hot key."""
    cache = LFUCache(3)
    cache.put("home", "page")
    for _ in range(10):
        cache.get("home")
    for i in range(100):
        cache.put(f"scan{i}", i)
    assert "home" in cache


def test_delete_keeps_structure_consistent():
    cache = LFUCache(2)
    cache.put("a", 1)
    cache.put("b", 2)
    cache.get("b")
    assert cache.delete("a") is True
    assert cache.delete("a") is False
    cache.put("c", 3)
    cache.put("d", 4)  # must evict c (count 1), not b (count 2)
    assert sorted(cache.keys()) == ["b", "d"]


def test_on_evict_hook_and_stats():
    evicted = []
    cache = LFUCache(1, on_evict=lambda k, v: evicted.append(k))
    cache.put("a", 1)
    cache.put("b", 2)
    assert evicted == ["a"]
    assert cache.stats.evictions == 1
    assert cache.get("a") is None and cache.stats.misses == 1


def test_rejects_non_positive_capacity():
    with pytest.raises(ValueError):
        LFUCache(-1)
