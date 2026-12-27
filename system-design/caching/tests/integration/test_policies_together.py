"""Integration: the examples combined with each other in-process.

Author: Animesh Kumar Dubey
"""

import random
import threading

import pytest

from caching import (
    CacheAsideRepository,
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

pytestmark = pytest.mark.integration


def skewed_keys(n, seed=42, universe=200):
    """A seeded, skewed workload: a few keys are very popular (roughly Zipf)."""
    rng = random.Random(seed)
    weights = [1 / (rank + 1) for rank in range(universe)]
    return rng.choices([f"k{i}" for i in range(universe)], weights=weights, k=n)


def test_cache_aside_accepts_lru_or_lfu_and_both_cut_database_load():
    keys = skewed_keys(5_000)
    rows = {f"k{i}": i for i in range(200)}
    reads = {}
    for name, cache in (("lru", LRUCache(20)), ("lfu", LFUCache(20))):
        db = FakeDatabase(rows)
        repo = CacheAsideRepository(db, cache)
        for k in keys:
            assert repo.get(k) == rows[k]
        reads[name] = db.reads
    # Both caches hold 10% of the keys yet absorb over 40% of the reads
    # (LRU about 47%, LFU about 57% with this seed).
    assert all(r < 3_000 for r in reads.values())
    # On a stable skewed workload, frequency beats recency.
    assert reads["lfu"] < reads["lru"]


def test_write_policies_trade_database_writes_against_durability():
    updates = [(f"k{i % 5}", i) for i in range(100)]
    through_db, back_db = FakeDatabase(), FakeDatabase()
    through = WriteThroughCache(through_db, LRUCache(10))
    back = WriteBackCache(back_db, capacity=10)
    for key, value in updates:
        through.put(key, value)
        back.put(key, value)
    back.flush()
    assert through_db.writes == 100
    assert back_db.writes == 5
    assert through_db.snapshot() == back_db.snapshot()


def test_without_single_flight_every_concurrent_miss_hits_the_database():
    """The problem example 5 solves, shown with the same TTL cache and database."""
    n = 10
    barrier = threading.Barrier(n, timeout=5)
    db = FakeDatabase({"hot": 1}, on_read=lambda _k: barrier.wait())
    cache = TTLCache(ttl=60, clock=FakeClock())

    def naive_get():
        if cache.get("hot") is None:
            cache.put("hot", db.read("hot"))

    threads = [threading.Thread(target=naive_get) for _ in range(n)]
    for t in threads:
        t.start()
    for t in threads:
        t.join(5)
    assert db.reads == n  # every request reached the database


def test_single_flight_with_ttl_jitter_after_mass_expiry():
    """Expire a batch of keys together and reload them all concurrently: one read per key."""
    clock = FakeClock()
    release = threading.Event()
    release.set()
    db = FakeDatabase({f"k{i}": i for i in range(10)}, on_read=lambda _k: release.wait(10))
    flight = SingleFlight()
    loader = CoalescingLoader(TTLCache(ttl=10, clock=clock, jitter=0.2, seed=1), db.read, flight)
    for i in range(10):
        loader.get(f"k{i}")
    clock.advance(12.5)  # past the largest jittered TTL (10 * 1.2)
    release.clear()  # the reloads now wait until all 50 callers have arrived
    threads = [threading.Thread(target=loader.get, args=(f"k{i % 10}",)) for i in range(50)]
    for t in threads:
        t.start()
    tick = threading.Event()
    for _ in range(2_000):
        if sum(flight.pending_waiters(f"k{i}") for i in range(10)) == 40:
            break
        tick.wait(0.005)
    release.set()
    for t in threads:
        t.join(5)
    assert all(db.reads_by_key[f"k{i}"] == 2 for i in range(10))  # first load + one reload for 5 callers
    assert all(loader.get(f"k{i}") == i for i in range(10))
