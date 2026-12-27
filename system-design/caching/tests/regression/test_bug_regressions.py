"""Named regressions: each test guards against one bug that is easy to reintroduce.

The test name says which bug. If one fails, read its docstring before
"fixing" the test.

Author: Animesh Kumar Dubey
"""

import threading
from collections import OrderedDict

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
    WriteThroughCache,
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


@pytest.mark.parametrize("policy", [LRUCache, LFUCache])
def test_entry_stays_when_the_eviction_hook_fails(policy):
    """Bug: the victim was removed before the hook ran, so when saving it
    failed, it was gone from the cache and never reached the database."""
    def cannot_save(key, value):
        raise ConnectionError("database down")

    cache = policy(1, on_evict=cannot_save)
    cache.put("a", "unsaved")
    with pytest.raises(ConnectionError):
        cache.put("b", 2)
    assert cache.keys() == ["a"] and cache.get("a") == "unsaved" and cache.stats.evictions == 0


def test_write_back_keeps_a_dirty_entry_when_the_database_refuses_it():
    """Bug: a failed write during an eviction (even one caused by a ``get`` of
    another key) cleared the dirty mark first, and the accepted write was lost."""
    class FlakyDb(FakeDatabase):
        down = False

        def write(self, key, value):
            if self.down:
                raise ConnectionError("database down")
            super().write(key, value)

    db = FlakyDb({"x": 1})
    store = WriteBackCache(db, capacity=1)
    store.put("a", "accepted")
    db.down = True
    with pytest.raises(ConnectionError):
        store.get("x")
    db.down = False
    assert store.dirty_keys() == ["a"] and store.flush() == 1
    assert db.snapshot() == {"x": 1, "a": "accepted"}


def test_write_through_two_writers_leave_the_newest_value_in_the_cache():
    """Bug: writer A committed first but set the cache last, so the cache kept
    A's value for ever while the database held B's."""
    a_committed, b_done = threading.Event(), threading.Event()

    class PausedAfterA(FakeDatabase):
        def write(self, key, value):
            super().write(key, value)
            if value == "A":
                a_committed.set()
                b_done.wait(0.3)  # with the lock B cannot get here, so A goes on after the wait

    db = PausedAfterA()
    store = WriteThroughCache(db, LRUCache(10))
    a = threading.Thread(target=store.put, args=("k", "A"))
    a.start()
    assert a_committed.wait(5)
    store.put("k", "B")
    b_done.set()
    a.join(5)
    assert db.snapshot() == {"k": "B"} and store.get("k") == "B"


def test_full_ttl_cache_does_not_scan_every_entry_on_put():
    """Bug: every put into a full cache swept all entries for expired ones, so
    a miss cost O(n) and blocked every other thread meanwhile."""
    looked_at = []

    class Counting(OrderedDict):
        def items(self):
            for pair in super().items():
                looked_at.append(pair[0])
                yield pair

    cache = TTLCache(ttl=60, clock=FakeClock(), max_entries=2_000)
    for i in range(2_000):
        cache.put(i, i)
    cache._data = Counting(cache._data)
    looked_at.clear()
    cache.put("new", 1)
    assert len(cache) == 2_000 and "new" in cache and 0 not in cache
    assert len(looked_at) <= 10


def test_load_that_began_before_a_write_does_not_fill_the_cache():
    """Bug: the write deleted the cached copy while an older read was still on
    its way back; the old row then went into the cache and stayed for the TTL."""
    rows = {"k": "old"}
    loader = CoalescingLoader(TTLCache(ttl=60, clock=FakeClock()), None)

    def read_then_somebody_writes(key):
        row = rows[key]
        rows[key] = "new"
        loader.invalidate(key)
        return row

    loader.loader = read_then_somebody_writes
    assert loader.get("k") == "old"
    loader.loader = rows.get
    assert loader.get("k") == "new"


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
