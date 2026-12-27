"""Integration tests for redis/caching against the real server: TTLs, cache-aside, write patterns, stampede lock.

Author: Animesh Kumar Dubey
"""

import os
import time

import pytest
import redis

from conftest import DATABASES_DIR, load_lesson, require

pytestmark = pytest.mark.integration

lesson = load_lesson(DATABASES_DIR / "redis" / "caching" / "caching.py")


@pytest.fixture
def r():
    require("redis")
    client = redis.Redis.from_url(os.environ.get("REDIS_URL", lesson.DEFAULT_URL), decode_responses=True)
    lesson.reset(client)
    yield client
    lesson.reset(client)
    client.close()


def test_ttl_report(r):
    k = lesson.key("k")
    assert lesson.ttl_report(r, k) == "missing"
    r.set(k, 1)
    assert lesson.ttl_report(r, k) == "no expiry"
    r.expire(k, 100)
    assert lesson.ttl_report(r, k) == "expires"
    r.persist(k)
    assert lesson.ttl_report(r, k) == "no expiry"


def test_key_expires(r):
    k = lesson.key("short")
    r.set(k, 1, px=20)
    time.sleep(0.1)
    assert r.get(k) is None


def test_cache_aside_with_real_ttl(r):
    db = lesson.SlowDatabase({1: {"x": 1}})
    assert lesson.cache_aside_get(r, db, 1, ttl=50) == ({"x": 1}, "miss")
    assert lesson.cache_aside_get(r, db, 1) == ({"x": 1}, "hit")
    assert 0 < r.ttl(lesson.key("product", 1)) <= 50
    assert db.loads == 1


def test_not_found_is_cached_briefly(r):
    db = lesson.SlowDatabase({})
    lesson.cache_aside_get(r, db, 404, miss_ttl=5)
    assert r.get(lesson.key("product", 404)) == lesson.NOT_FOUND
    assert 0 < r.ttl(lesson.key("product", 404)) <= 5


def test_write_through_and_write_behind(r):
    db = lesson.SlowDatabase({})
    lesson.write_through(r, db, 1, {"v": 1})
    assert db.rows[1] == {"v": 1} and r.exists(lesson.key("product", 1))
    for v in range(3):
        lesson.write_behind(r, 2, {"v": v})
    assert 2 not in db.rows and r.llen(lesson.key("writebehind")) == 3
    assert lesson.flush_write_behind(r, db, batch=2) == 3
    assert db.rows[2] == {"v": 2} and r.exists(lesson.key("writebehind")) == 0


def test_stampede_lock_loads_once(r):
    db = lesson.SlowDatabase({1: {"v": 1}}, delay=0.15)
    assert lesson.stampede(r, db, 1, 10, use_lock=True) == 1
    assert r.exists(lesson.key("product", 1, "lock")) == 0


def test_flusher_crash_loses_no_write(r):
    """The queue entry may go only after its row is in the database: a pop first loses the batch."""
    class FailingDatabase(lesson.SlowDatabase):
        def save(self, row_id, value):
            if row_id == 2 and not self.writes > 5:
                self.writes += 5
                raise ConnectionError("database down")
            super().save(row_id, value)

    db = FailingDatabase({})
    for row_id in (1, 2, 3):
        lesson.write_behind(r, row_id, {"v": row_id})
    with pytest.raises(ConnectionError):
        lesson.flush_write_behind(r, db)
    lesson.flush_write_behind(r, db)  # the next run
    assert db.rows == {1: {"v": 1}, 2: {"v": 2}, 3: {"v": 3}}


def test_locked_read_understands_and_writes_the_not_found_sentinel(r):
    db = lesson.SlowDatabase({})
    assert lesson.cache_aside_get(r, db, 404) == (None, "miss")
    assert lesson.get_with_lock(r, db, 404) is None  # cached by the other reader: no second load
    assert db.loads == 1
    assert lesson.get_with_lock(r, db, 405, miss_ttl=5) is None
    assert 0 < r.ttl(lesson.key("product", 405)) <= 5


def test_lock_winner_looks_in_the_cache_again(r):
    """A reader that missed just before the rebuild ended gets the free lock: it must not load again."""
    class LateReader:
        """The same client, but its first GET is answered from before the rebuild."""
        def __init__(self):
            self.first = True

        def __getattr__(self, name):
            return getattr(r, name)

        def get(self, k):
            first, self.first = self.first, False
            return None if first else r.get(k)

    db = lesson.SlowDatabase({1: {"v": 1}})
    lesson.get_with_lock(r, db, 1)
    assert lesson.get_with_lock(LateReader(), db, 1) == {"v": 1}
    assert db.loads == 1


def test_stampede_without_lock_loads_many_times(r):
    db = lesson.SlowDatabase({1: {"v": 1}}, delay=0.15)
    assert lesson.stampede(r, db, 1, 10, use_lock=False) == 10


def test_eviction_policy_is_read(r):
    assert lesson.eviction_policy(r) in {
        "noeviction", "allkeys-lru", "allkeys-lfu", "allkeys-random",
        "volatile-lru", "volatile-lfu", "volatile-random", "volatile-ttl"}
