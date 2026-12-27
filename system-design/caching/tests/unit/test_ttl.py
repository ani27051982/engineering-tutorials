"""Unit tests for example 3, the TTL cache with an injected clock.

Author: Animesh Kumar Dubey
"""

import pytest

from caching import FakeClock, TTLCache

pytestmark = pytest.mark.unit


def test_entry_lives_until_ttl_then_expires():
    clock = FakeClock()
    cache = TTLCache(ttl=10, clock=clock)
    cache.put("a", 1)
    clock.advance(9.999)
    assert cache.get("a") == 1
    clock.advance(0.001)
    assert cache.get("a") is None
    assert cache.stats.expirations == 1


def test_per_entry_ttl_overrides_default():
    clock = FakeClock()
    cache = TTLCache(ttl=10, clock=clock)
    cache.put("short", 1, ttl=1)
    cache.put("long", 2)
    clock.advance(2)
    assert "short" not in cache and "long" in cache
    assert cache.ttl_remaining("long") == pytest.approx(8)
    assert cache.ttl_remaining("short") is None


def test_overwrite_resets_deadline():
    clock = FakeClock()
    cache = TTLCache(ttl=5, clock=clock)
    cache.put("a", 1)
    clock.advance(4)
    cache.put("a", 2)
    clock.advance(4)
    assert cache.get("a") == 2


def test_purge_expired_removes_only_dead_entries():
    clock = FakeClock()
    cache = TTLCache(ttl=5, clock=clock)
    cache.put("old", 1)
    clock.advance(3)
    cache.put("new", 2)
    clock.advance(3)
    assert len(cache) == 2  # lazy expiry has not run yet
    assert cache.purge_expired() == 1
    assert len(cache) == 1 and "new" in cache


def test_max_entries_prefers_dropping_expired_over_live():
    clock = FakeClock()
    cache = TTLCache(ttl=5, clock=clock, max_entries=2)
    cache.put("dead", 1, ttl=1)
    cache.put("live", 2)
    clock.advance(2)
    cache.put("new", 3)
    assert "live" in cache and "new" in cache
    assert cache.stats.evictions == 0 and cache.stats.expirations == 1


def test_max_entries_falls_back_to_lru_eviction():
    clock = FakeClock()
    cache = TTLCache(ttl=100, clock=clock, max_entries=2)
    cache.put("a", 1)
    cache.put("b", 2)
    cache.get("a")
    cache.put("c", 3)
    assert "b" not in cache and cache.stats.evictions == 1


def test_peek_and_keys_do_not_touch_recency_or_stats():
    clock = FakeClock()
    cache = TTLCache(ttl=5, clock=clock, max_entries=2)
    cache.put("a", 1)
    cache.put("b", 2)
    assert cache.peek("a") == 1 and cache.peek("zz", "none") == "none"
    assert cache.keys() == ["a", "b"]  # "a" is still the next victim
    clock.advance(5)
    assert cache.peek("a") is None and cache.keys() == ["a", "b"]  # expired, not yet purged
    assert cache.stats.lookups == 0 and cache.stats.expirations == 0


def test_jitter_can_outlive_the_ttl_by_its_own_share_only():
    clock = FakeClock()
    cache = TTLCache(ttl=30, clock=clock, jitter=0.1, seed=1)
    for i in range(200):
        cache.put(i, i)
    clock.advance(30)
    assert any(i in cache for i in range(200))  # the bound is ttl x (1 + jitter), not ttl
    clock.advance(3)
    assert not any(i in cache for i in range(200))


def test_jitter_is_seeded_and_bounded():
    def deadlines(seed):
        cache = TTLCache(ttl=100, clock=FakeClock(), jitter=0.1, seed=seed)
        for i in range(50):
            cache.put(i, i)
        return [cache.ttl_remaining(i) for i in range(50)]

    first = deadlines(7)
    assert first == deadlines(7)  # reproducible
    assert all(90 <= d <= 110 for d in first)
    assert len(set(first)) > 1  # actually spread out


@pytest.mark.parametrize("kwargs", [{"ttl": 0}, {"ttl": 1, "jitter": 1.0}, {"ttl": 1, "max_entries": 0}])
def test_rejects_bad_configuration(kwargs):
    with pytest.raises(ValueError):
        TTLCache(**kwargs)


def test_fake_clock_cannot_go_backwards():
    with pytest.raises(ValueError):
        FakeClock().advance(-1)
