"""Unit tests for the node-local LRU cache with a TTL.

Author: Animesh Kumar Dubey
"""

import pytest

from scaling.cache import LocalCache
from scaling.clock import FakeClock

pytestmark = pytest.mark.unit


def test_lru_eviction_and_counters():
    cache = LocalCache(2, 1_000, FakeClock())
    cache.put("a", 1)
    cache.put("b", 2)
    assert cache.get("a") == 1  # a is now most recent
    cache.put("c", 3)  # evicts b
    assert "b" not in cache and len(cache) == 2
    assert cache.get("b") is None
    assert (cache.hits, cache.misses, cache.evictions) == (1, 1, 1)
    assert cache.hit_rate == 0.5
    assert cache.keys() == ["a", "c"]


def test_ttl_expiry_counts_as_a_miss():
    clock = FakeClock()
    cache = LocalCache(10, 100, clock)
    cache.put("a", 1)
    clock.advance(99)
    assert cache.get("a") == 1
    clock.advance(1)
    assert cache.get("a") is None and cache.expired == 1


def test_invalidate_and_clear():
    cache = LocalCache(10, 100, FakeClock())
    cache.put("a", 1)
    assert cache.invalidate("a") is True
    assert cache.invalidate("a") is False
    assert cache.invalidations == 2
    cache.put("b", 2)
    cache.clear()
    assert len(cache) == 0


def test_zero_capacity_stores_nothing_and_bad_args_raise():
    cache = LocalCache(0, 100, FakeClock())
    cache.put("a", 1)
    assert cache.get("a") is None and cache.hit_rate == 0.0
    with pytest.raises(ValueError):
        LocalCache(10, 0, FakeClock())
