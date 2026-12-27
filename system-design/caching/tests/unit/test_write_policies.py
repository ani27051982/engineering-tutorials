"""Unit tests for example 4: cache-aside, write-through and write-back.

Author: Animesh Kumar Dubey
"""

import threading

import pytest

from caching import CacheAsideRepository, FakeDatabase, LRUCache, WriteBackCache, WriteThroughCache

pytestmark = pytest.mark.unit


class FlakyDb(FakeDatabase):
    """Refuses writes while ``down``."""

    down = False

    def write(self, key, value):
        if self.down:
            raise ConnectionError("database down")
        super().write(key, value)


def test_fake_database_counts_reads_and_writes():
    db = FakeDatabase({"a": 1})
    assert db.read("a") == 1 and db.read("zz") is None
    db.write("b", 2)
    assert db.counters() == {"reads": 2, "writes": 1}
    assert db.reads_by_key == {"a": 1}  # ids without a row are not collected
    assert db.snapshot() == {"a": 1, "b": 2}


def test_cache_aside_reads_db_once_then_serves_from_cache():
    db = FakeDatabase({"a": 1})
    repo = CacheAsideRepository(db, LRUCache(10))
    assert [repo.get("a") for _ in range(5)] == [1] * 5
    assert db.reads == 1


def test_cache_aside_update_invalidates_instead_of_updating():
    db = FakeDatabase({"a": 1})
    repo = CacheAsideRepository(db, LRUCache(10))
    repo.get("a")
    repo.update("a", 2)
    assert "a" not in repo.cache
    assert repo.get("a") == 2
    assert db.counters() == {"reads": 2, "writes": 1}


def test_cache_aside_does_not_cache_missing_rows():
    db = FakeDatabase()
    repo = CacheAsideRepository(db, LRUCache(10))
    repo.get("ghost")
    repo.get("ghost")
    assert db.reads == 2


def test_write_through_writes_both_and_reads_need_no_db():
    db = FakeDatabase()
    store = WriteThroughCache(db, LRUCache(10))
    store.put("a", 1)
    assert db.snapshot() == {"a": 1}
    assert store.get("a") == 1
    assert db.reads == 0


def test_write_through_readers_that_waited_for_the_lock_do_not_read_the_database_again():
    second_missed = threading.Event()

    class TellsOfASecondMiss(LRUCache):
        misses_seen = 0

        def get(self, key, default=None):
            value = super().get(key, default)
            self.misses_seen += 1
            if self.misses_seen == 2:
                second_missed.set()
            return value

    # The first read ends only when the second reader has missed too.
    db = FakeDatabase({"a": 1}, on_read=lambda key: second_missed.wait(5))
    store = WriteThroughCache(db, TellsOfASecondMiss(10))
    got = []
    readers = [threading.Thread(target=lambda: got.append(store.get("a"))) for _ in range(2)]
    for reader in readers:
        reader.start()
    for reader in readers:
        reader.join(10)
    assert got == [1, 1] and db.reads == 1 and store.cache.stats.misses == 2


def test_write_through_leaves_cache_untouched_when_db_fails():
    class BrokenDb(FakeDatabase):
        def write(self, key, value):
            raise IOError("disk full")

    store = WriteThroughCache(BrokenDb(), LRUCache(10))
    with pytest.raises(IOError):
        store.put("a", 1)
    assert "a" not in store.cache


def test_write_back_coalesces_writes_until_flush():
    db = FakeDatabase()
    store = WriteBackCache(db, capacity=10)
    for i in range(10):
        store.put("counter", i)
    assert db.writes == 0
    assert store.dirty_keys() == ["counter"]
    assert store.flush() == 1
    assert db.snapshot() == {"counter": 9} and db.writes == 1
    assert store.dirty_keys() == []


def test_write_back_auto_flushes_at_max_dirty():
    db = FakeDatabase()
    store = WriteBackCache(db, capacity=10, max_dirty=3)
    store.put("a", 1)
    store.put("b", 2)
    assert db.writes == 0
    store.put("c", 3)
    assert db.writes == 3 and store.dirty_keys() == []


def test_write_back_crash_loses_dirty_data():
    db = FakeDatabase()
    store = WriteBackCache(db, capacity=10)
    store.put("a", 1)
    store.flush()
    store.put("b", 2)
    assert store.crash() == ["b"]
    assert db.snapshot() == {"a": 1}
    assert store.get("a") == 1  # reloaded from the database after the "restart"


def test_write_back_refuses_new_entries_while_the_database_is_down_and_the_cache_is_full():
    db = FlakyDb()
    store = WriteBackCache(db, capacity=2)
    store.put("a", 1)
    store.put("b", 2)
    db.down = True
    with pytest.raises(ConnectionError):
        store.put("c", 3)
    assert store.dirty_keys() == ["a", "b"] and "c" not in store.cache
    assert store.get("a") == 1  # still served
    db.down = False
    store.put("c", 3)  # now there is room: "b" went to the database first
    assert db.snapshot() == {"b": 2} and store.dirty_keys() == ["a", "c"]


def test_write_back_reads_load_clean_entries():
    db = FakeDatabase({"a": 1})
    store = WriteBackCache(db, capacity=2)
    assert store.get("a") == 1
    assert store.dirty_keys() == []
    with pytest.raises(ValueError):
        WriteBackCache(db, capacity=2, max_dirty=0)
