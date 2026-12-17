"""Named regressions: each test guards against one bug that is easy to reintroduce.

The test name says which bug. If one fails, read its docstring before
"fixing" the test.

Author: Animesh Kumar Dubey
"""

import threading

import pytest

from caching import (
    CoalescingLoader,
    FakeClock,
    FakeDatabase,
    LFUCache,
    LRUCache,
    SingleFlight,
    TTLCache,
    WriteBackCache,
)

pytestmark = pytest.mark.regression


def test_lru_get_refreshes_recency():
    """Bug: ``get`` forgot ``move_to_end``, silently turning LRU into FIFO."""
    cache = LRUCache(2)
    cache.put("a", 1)
    cache.put("b", 2)
    cache.get("a")
    cache.put("c", 3)
    assert "a" in cache and "b" not in cache


def test_lru_cached_none_is_a_hit_not_a_miss():
    """Bug: using ``None`` as the "missing" marker made cached None values look
    like misses, so every request for them went to the database."""
    cache = LRUCache(4)
    cache.put("deleted-user", None)
    assert cache.get("deleted-user", object()) is None
    assert cache.stats.hits == 1 and cache.stats.misses == 0


def test_lfu_update_at_capacity_does_not_evict():
    """Bug: ``put`` on an existing key ran the "cache is full" branch first and
    evicted an innocent key even though the size does not change."""
    cache = LFUCache(2)
    cache.put("a", 1)
    cache.put("b", 2)
    cache.put("a", 10)
    assert len(cache) == 2 and "b" in cache and cache.stats.evictions == 0


def test_lfu_tie_break_evicts_least_recent_among_least_frequent():
    """Bug: a plain set per count bucket evicted an arbitrary key on ties."""
    cache = LFUCache(3)
    for k in ("a", "b", "c"):
        cache.put(k, k)
    cache.put("d", "d")  # a, b, c all have count 1; a is the oldest
    assert "a" not in cache and {"b", "c", "d"} <= set(cache.keys())


def test_ttl_entry_is_expired_exactly_at_deadline():
    """Bug: ``now > expires_at`` served an entry one tick past its TTL. With a
    TTL meant as "at most N seconds old", the deadline itself is already too old."""
    clock = FakeClock()
    cache = TTLCache(ttl=5, clock=clock)
    cache.put("a", 1)
    clock.advance(5)
    assert cache.get("a") is None
    assert "a" not in cache


def test_write_back_flushes_dirty_entry_on_eviction():
    """Bug: evicting a dirty entry dropped the only copy of an unsaved write."""
    db = FakeDatabase()
    store = WriteBackCache(db, capacity=1)
    store.put("a", "unsaved")
    store.put("b", "pushes a out")
    assert db.snapshot() == {"a": "unsaved"}
    assert store.get("a") == "unsaved"


def test_single_flight_releases_waiters_when_loader_raises():
    """Bug: when the leader's function raised, followers waited forever and the
    key stayed registered, so every later call joined a dead call."""
    flight = SingleFlight()
    release = threading.Event()
    errors = []

    def failing():
        release.wait(5)
        raise RuntimeError("database down")

    def call():
        try:
            flight.do("k", failing)
        except RuntimeError as exc:
            errors.append(str(exc))

    threads = [threading.Thread(target=call) for _ in range(5)]
    for t in threads:
        t.start()
    tick = threading.Event()
    for _ in range(1000):
        if flight.pending_waiters("k") == 4:
            break
        tick.wait(0.005)
    release.set()
    for t in threads:
        t.join(5)
        assert not t.is_alive(), "a follower is stuck waiting"
    assert errors == ["database down"] * 5
    assert not flight.in_flight("k")
    assert flight.do("k", lambda: "recovered") == ("recovered", False)


def test_coalescing_loader_does_not_cache_failed_loads():
    """Bug: storing the exception (or None) after a failed load served the
    failure from cache until the TTL ran out."""
    attempts = []

    def flaky(key):
        attempts.append(key)
        if len(attempts) == 1:
            raise TimeoutError("slow replica")
        return "ok"

    loader = CoalescingLoader(TTLCache(ttl=60, clock=FakeClock()), flaky)
    with pytest.raises(TimeoutError):
        loader.get("k")
    assert loader.get("k") == "ok"
    assert len(attempts) == 2
