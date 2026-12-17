"""Unit tests for example 1, the LRU cache.

Author: Animesh Kumar Dubey
"""

import pytest

from caching import LRUCache

pytestmark = pytest.mark.unit


def test_get_returns_default_on_miss_and_counts_it():
    cache = LRUCache(2)
    assert cache.get("a") is None
    assert cache.get("a", "dflt") == "dflt"
    assert cache.stats.misses == 2 and cache.stats.hits == 0


def test_evicts_least_recently_used_when_full():
    cache = LRUCache(2)
    cache.put("a", 1)
    cache.put("b", 2)
    cache.get("a")  # a is now more recent than b
    cache.put("c", 3)
    assert "b" not in cache
    assert cache.keys() == ["a", "c"]
    assert cache.stats.evictions == 1


def test_update_existing_key_does_not_evict_and_refreshes_recency():
    cache = LRUCache(2)
    cache.put("a", 1)
    cache.put("b", 2)
    cache.put("a", 10)
    assert len(cache) == 2 and cache.stats.evictions == 0
    cache.put("c", 3)
    assert cache.keys() == ["a", "c"]
    assert cache.peek("a") == 10


def test_on_evict_hook_receives_victim():
    evicted = []
    cache = LRUCache(1, on_evict=lambda k, v: evicted.append((k, v)))
    cache.put("a", 1)
    cache.put("b", 2)
    assert evicted == [("a", 1)]


def test_none_is_a_real_cached_value():
    cache = LRUCache(1)
    cache.put("a", None)
    assert cache.get("a", "missing") is None
    assert cache.stats.hits == 1


def test_delete_and_hit_ratio():
    cache = LRUCache(3)
    cache.put("a", 1)
    assert cache.delete("a") is True
    assert cache.delete("a") is False
    cache.put("b", 2)
    cache.get("b")
    cache.get("x")
    assert cache.stats.hit_ratio == 0.5


def test_rejects_non_positive_capacity():
    with pytest.raises(ValueError):
        LRUCache(0)
