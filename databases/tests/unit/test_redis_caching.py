"""Unit tests for redis/caching: cache-aside logic against an in-memory fake, XFetch maths.

Author: Animesh Kumar Dubey
"""

import pytest

from conftest import DATABASES_DIR, load_lesson

pytestmark = pytest.mark.unit

lesson = load_lesson(DATABASES_DIR / "redis" / "caching" / "caching.py")


class FakeRedis:
    """Just enough of GET / SET / DELETE to run cache-aside without a server."""

    def __init__(self):
        self.data, self.ttls = {}, {}

    def get(self, k):
        return self.data.get(k)

    def set(self, k, v, ex=None, **_):
        self.data[k] = v
        self.ttls[k] = ex
        return True

    def delete(self, *keys):
        return sum(self.data.pop(k, None) is not None for k in keys)


def test_cache_aside_loads_once_then_hits():
    r, db = FakeRedis(), lesson.SlowDatabase({1: {"name": "a"}})
    assert lesson.cache_aside_get(r, db, 1) == ({"name": "a"}, "miss")
    assert lesson.cache_aside_get(r, db, 1) == ({"name": "a"}, "hit")
    assert db.loads == 1
    assert r.ttls[lesson.key("product", 1)] == 300


def test_missing_rows_are_cached_with_a_shorter_ttl():
    r, db = FakeRedis(), lesson.SlowDatabase({})
    assert lesson.cache_aside_get(r, db, 5, miss_ttl=7) == (None, "miss")
    assert lesson.cache_aside_get(r, db, 5) == (None, "hit")
    assert db.loads == 1
    assert r.ttls[lesson.key("product", 5)] == 7


def test_update_deletes_the_cached_copy():
    r, db = FakeRedis(), lesson.SlowDatabase({1: {"v": 1}})
    lesson.cache_aside_get(r, db, 1)
    lesson.update_and_invalidate(r, db, 1, {"v": 2})
    assert lesson.key("product", 1) not in r.data
    assert lesson.cache_aside_get(r, db, 1) == ({"v": 2}, "miss")


@pytest.mark.parametrize("ttl_left, rand, expected", [
    (100, 0.5, False),   # far from expiry: almost never refresh
    (0.1, 0.5, True),    # about to expire: refresh
    (5, 0.001, True),    # a very small random number triggers an early refresh
])
def test_should_refresh_early(ttl_left, rand, expected):
    assert lesson.should_refresh_early(ttl_left, 1.0, 1.0, rand) is expected


def test_slow_database_counts_loads_and_writes():
    db = lesson.SlowDatabase({1: "x"})
    db.load(1)
    db.load(2)
    db.save(3, "y")
    assert (db.loads, db.writes, db.rows[3]) == (2, 1, "y")
