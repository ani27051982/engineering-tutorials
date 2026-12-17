"""Regression tests for the Redis lessons: golden demo output plus named bugs.

Author: Animesh Kumar Dubey

Each lesson's ``demo`` prints only deterministic facts (no timestamps, generated ids or
timings), so its output is compared byte for byte with tests/regression/golden/redis-<topic>.txt.
Rewrite the files with ``make golden`` (GOLDEN_UPDATE=1) after an intended change and review
the diff. The named tests below each guard one bug that is easy to reintroduce.
"""

import os
import time

import pytest
import redis

from conftest import DATABASES_DIR, assert_golden, capture, load_lesson, require

pytestmark = pytest.mark.regression

TOPICS = ["datatypes", "caching", "leaderboards", "messaging", "ratelimiting",
          "transactions", "persistence", "vectorsearch"]
LESSONS = {t: load_lesson(DATABASES_DIR / "redis" / t / f"{t}.py") for t in TOPICS}


def client(lesson) -> redis.Redis:
    require("redis")
    return redis.Redis.from_url(os.environ.get("REDIS_URL", lesson.DEFAULT_URL), decode_responses=True)


@pytest.fixture
def fresh():
    """fresh(topic) -> (lesson, client) with the topic's namespace emptied; cleaned up after."""
    used = []

    def make(topic):
        lesson = LESSONS[topic]
        r = client(lesson)
        lesson.reset(r)
        used.append((lesson, r))
        return lesson, r

    yield make
    for lesson, r in used:
        lesson.reset(r)
        r.close()


@pytest.mark.parametrize("topic", TOPICS)
def test_demo_output_matches_golden(fresh, topic):
    lesson, r = fresh(topic)
    assert_golden(f"redis-{topic}", capture(lesson.demo, r))


@pytest.mark.parametrize("topic", TOPICS)
def test_demo_is_rerunnable_after_reset(fresh, topic):
    """Bug: a demo that leaves state behind (an index, a group, a function) fails on run two."""
    lesson, r = fresh(topic)
    first = capture(lesson.demo, r)
    lesson.reset(r)
    assert capture(lesson.demo, r) == first


def test_reset_leaves_no_keys_behind(fresh):
    for topic in TOPICS:
        lesson, r = fresh(topic)
        capture(lesson.demo, r)
        lesson.reset(r)
        assert list(r.scan_iter(match=lesson.PREFIX + "*")) == [], topic


def test_lock_release_never_deletes_another_clients_lock(fresh):
    lesson, r = fresh("ratelimiting")
    lesson.acquire_lock(r, "x", 10_000, token="B")
    assert lesson.release_lock(r, "x", "A") is False
    assert r.get(lesson.key("lock", "x")) == "B"


def test_token_bucket_does_not_truncate_fractional_tokens(fresh):
    """Bug: returning a Lua number turns 1.5 tokens into 1."""
    lesson, r = fresh("ratelimiting")
    lesson.token_bucket_allow(r, "f", 2, 1, 0, cost=2)
    assert lesson.token_bucket_allow(r, "f", 2, 1, 1500, cost=1) == (True, 0.5)


def test_fixed_window_counter_always_gets_a_ttl(fresh):
    """Bug: INCR without EXPIRE in the same transaction leaves a counter that never expires."""
    lesson, r = fresh("ratelimiting")
    for t in range(5):
        lesson.fixed_window_allow(r, "ttl", 100, 10, t)
    assert r.ttl(lesson.window_key("ttl", 10, 0)) > 0


def test_leaderboard_top_is_highest_first(fresh):
    """Bug: plain ZRANGE (ascending) returns the worst players as the 'top'."""
    lesson, r = fresh("leaderboards")
    b = lesson.key("b")
    r.zadd(b, {"low": 1, "high": 100, "mid": 50})
    assert [n for n, _ in lesson.top(r, b, 2)] == ["high", "mid"]
    assert lesson.rank_of(r, b, "high") == 1  # 1-based, not ZREVRANK's 0


def test_cache_update_does_not_serve_stale_value(fresh):
    lesson, r = fresh("caching")
    db = lesson.SlowDatabase({1: {"v": 1}})
    lesson.cache_aside_get(r, db, 1)
    lesson.update_and_invalidate(r, db, 1, {"v": 2})
    assert lesson.cache_aside_get(r, db, 1)[0] == {"v": 2}


def test_stampede_lock_is_released_even_if_the_loader_fails(fresh):
    lesson, r = fresh("caching")

    class Broken(lesson.SlowDatabase):
        def load(self, row_id):
            raise RuntimeError("database down")

    with pytest.raises(RuntimeError):
        lesson.get_with_lock(r, Broken({}), 1)
    assert r.exists(lesson.key("product", 1, "lock")) == 0


def test_watch_conflict_retries_instead_of_overwriting(fresh):
    lesson, r = fresh("transactions")
    a, b = lesson.key("a"), lesson.key("b")
    r.mset({a: 50, b: 0})
    lesson.transfer(r, a, b, 10, interfere=lambda n: n == 1 and r.incrby(a, 100))
    assert r.get(a) == "140"  # the concurrent deposit survived


def test_subscribe_waits_for_confirmation(fresh):
    """Bug: publishing right after SUBSCRIBE is sent, before the server registered it, loses it."""
    lesson, r = fresh("messaging")
    chan = lesson.key("chan", "race")
    for i in range(20):
        ps = lesson.subscribe(r, channels=[chan])
        try:
            assert r.publish(chan, str(i)) == 1
        finally:
            ps.close()
        deadline = time.monotonic() + 2
        while r.pubsub_numsub(chan)[0][1] and time.monotonic() < deadline:
            time.sleep(0.01)


def test_hash_tag_with_empty_braces_hashes_the_whole_key():
    lesson = LESSONS["persistence"]
    assert lesson.key_slot("foo{}{bar}") == lesson.crc16(b"foo{}{bar}") % 16384


def test_vector_of_wrong_size_is_refused_by_the_client():
    with pytest.raises(ValueError):
        LESSONS["vectorsearch"].to_bytes([0.1, 0.2, 0.3, 0.4, 0.5])
