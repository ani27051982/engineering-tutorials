"""Integration tests for redis/ratelimiting against the real server: the three limiters and the lock.

Author: Animesh Kumar Dubey
"""

import os
import time

import pytest
import redis

from conftest import DATABASES_DIR, load_lesson, require

pytestmark = pytest.mark.integration

lesson = load_lesson(DATABASES_DIR / "redis" / "ratelimiting" / "ratelimiting.py")


@pytest.fixture
def r():
    require("redis")
    client = redis.Redis.from_url(os.environ.get("REDIS_URL", lesson.DEFAULT_URL), decode_responses=True)
    lesson.reset(client)
    yield client
    lesson.reset(client)
    client.close()


def test_fixed_window(r):
    results = [lesson.fixed_window_allow(r, "u", 2, 10, 1000 + t) for t in (0, 1, 2)]
    assert results == [(True, 1), (True, 2), (False, 3)]
    assert lesson.fixed_window_allow(r, "u", 2, 10, 1010) == (True, 1)
    assert 0 < r.ttl(lesson.window_key("u", 10, 1000)) <= 20


def test_fixed_window_ttl_set_once(r):
    k = lesson.window_key("v", 10, 0)
    lesson.fixed_window_allow(r, "v", 5, 10, 0)
    r.expire(k, 5)  # pretend time passed
    lesson.fixed_window_allow(r, "v", 5, 10, 1)
    assert r.ttl(k) <= 5  # EXPIRE NX did not push the expiry forward


def test_sliding_log(r):
    allow = [lesson.sliding_log_allow(r, "u", 2, 1000, t, request_id=f"r{t}")[0] for t in (0, 100, 200, 1000, 1101)]
    assert allow == [True, True, False, True, True]


def test_sliding_log_same_millisecond_needs_unique_ids(r):
    a = lesson.sliding_log_allow(r, "u", 5, 1000, 50)
    b = lesson.sliding_log_allow(r, "u", 5, 1000, 50)
    assert a == (True, 1) and b == (True, 2)


def test_token_bucket(r):
    got = [lesson.token_bucket_allow(r, "u", 2, 1, t) for t in (0, 0, 0, 500, 1000)]
    assert got == [(True, 1.0), (True, 0.0), (False, 0.0), (False, 0.5), (True, 0.0)]
    assert lesson.token_bucket_allow(r, "u", 2, 1, 100_000) == (True, 1.0)  # capped at capacity


def test_token_bucket_cost_larger_than_capacity_never_passes(r):
    assert lesson.token_bucket_allow(r, "big", 3, 1, 0, cost=4) == (False, 3.0)


def test_lock_lifecycle(r):
    token = lesson.acquire_lock(r, "l", 10_000)
    assert token and lesson.acquire_lock(r, "l", 10_000) is None
    assert lesson.release_lock(r, "l", "someone-else") is False
    assert lesson.extend_lock(r, "l", "someone-else", 99_000) is False
    assert lesson.extend_lock(r, "l", token, 30_000) is True
    assert 10_000 < r.pttl(lesson.key("lock", "l")) <= 30_000
    assert lesson.release_lock(r, "l", token) is True
    assert lesson.acquire_lock(r, "l", 1000) is not None


def test_lock_expires(r):
    lesson.acquire_lock(r, "l", 30, token="A")
    time.sleep(0.1)
    assert lesson.acquire_lock(r, "l", 10_000, token="B") == "B"
    assert lesson.release_lock(r, "l", "A") is False
    assert r.get(lesson.key("lock", "l")) == "B"


def test_fencing_token_comes_with_the_lock_and_grows(r):
    """A holder whose lease is over cannot get a newer number than the client that has the lock."""
    assert lesson.acquire_fenced(r, "f", 30, "A") == 1
    time.sleep(0.1)
    assert lesson.acquire_fenced(r, "f", 10_000, "B") == 2
    assert lesson.acquire_fenced(r, "f", 10_000, "A") is None  # taken: no number either
    assert r.get(lesson.key("fence", "f")) == "2"
    assert 0 < r.pttl(lesson.key("lock", "f")) <= 10_000
