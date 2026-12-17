"""Integration tests for redis/datatypes against the real server: each type's commands behave as the lesson says.

Author: Animesh Kumar Dubey
"""

import os

import pytest
import redis

from conftest import DATABASES_DIR, load_lesson, require

pytestmark = pytest.mark.integration

lesson = load_lesson(DATABASES_DIR / "redis" / "datatypes" / "datatypes.py")


@pytest.fixture
def r():
    require("redis")
    client = redis.Redis.from_url(os.environ.get("REDIS_URL", lesson.DEFAULT_URL), decode_responses=True)
    lesson.reset(client)
    yield client
    lesson.reset(client)
    client.close()


def test_set_nx_xx_get(r):
    k = lesson.key("s")
    assert lesson.set_if_absent(r, k, "a", ttl_seconds=30) is True
    assert lesson.set_if_absent(r, k, "b") is False
    assert 0 < r.ttl(k) <= 30
    assert lesson.set_if_present(r, lesson.key("nope"), "x") is False
    assert r.exists(lesson.key("nope")) == 0
    assert lesson.swap_value(r, k, "c") == "a"
    assert r.ttl(k) == -1  # a plain SET drops the TTL


def test_incr_is_integer_only(r):
    assert lesson.increment(r, lesson.key("n"), 5) == 5
    r.set(lesson.key("t"), "text")
    with pytest.raises(redis.ResponseError, match="not an integer"):
        lesson.increment(r, lesson.key("t"))


def test_strings_are_binary_safe(r):
    data = bytes(range(256))
    assert lesson.roundtrip_bytes(lesson.raw_client(r), lesson.key("bin"), data) == data


def test_hash_fields_and_field_expiry(r):
    u = lesson.key("u")
    assert lesson.save_user(r, u, {"a": 1, "b": 2}) == 2
    assert lesson.save_user(r, u, {"a": 5}) == 0
    assert lesson.add_points(r, u, "b", 3) == 5
    assert lesson.load_user(r, u) == {"a": "5", "b": "5"}
    assert lesson.expire_field_now(r, u, "a") == 2
    assert lesson.load_user(r, u) == {"b": "5"}
    assert lesson.expire_field_now(r, u, "missing") == -2


def test_list_queue_is_fifo_and_lmove_is_atomic(r):
    q, work = lesson.key("q"), lesson.key("w")
    lesson.enqueue(r, q, "1", "2", "3")
    assert lesson.dequeue(r, q) == "1"
    assert lesson.claim_job(r, q, work) == "2"
    assert r.lrange(q, 0, -1) == ["3"] and r.lrange(work, 0, -1) == ["2"]
    assert lesson.claim_job(r, lesson.key("empty"), work) is None


def test_set_algebra(r):
    r.sadd(lesson.key("a"), "x", "y", "z")
    r.sadd(lesson.key("b"), "y", "w")
    assert lesson.set_algebra(r, lesson.key("a"), lesson.key("b")) == {
        "inter": ["y"], "union": ["w", "x", "y", "z"], "diff": ["x", "z"]}


def test_sorted_set_score_range(r):
    z = lesson.key("z")
    r.zadd(z, {"a": 1, "b": 2, "c": 3})
    assert lesson.scores_between(r, z, 2, 3) == [("b", 2.0), ("c", 3.0)]
    assert lesson.scores_between(r, z, "(2", 3) == [("c", 3.0)]


def test_stream_ids_must_grow_and_trim(r):
    s = lesson.key("s")
    for i in range(1, 6):
        lesson.append_event(r, s, {"i": i}, event_id=f"{i}-0")
    with pytest.raises(redis.ResponseError, match="equal or smaller"):
        lesson.append_event(r, s, {"i": 0}, event_id="3-0")
    assert lesson.trim_stream(r, s, 2) == 3
    assert [eid for eid, _ in r.xrange(s)] == ["4-0", "5-0"]
    auto = lesson.append_event(r, s, {"i": 9})
    assert auto.split("-")[0].isdigit() and r.xlen(s) == 3


def test_wrong_type_is_an_error(r):
    r.lpush(lesson.key("l"), "x")
    with pytest.raises(redis.ResponseError, match="WRONGTYPE"):
        r.get(lesson.key("l"))


def test_scan_finds_only_matching_keys(r):
    for i in range(30):
        r.set(lesson.key("many", i), i)
    r.set(lesson.key("other"), 1)
    found = lesson.scan_keys(r, lesson.key("many", "*"))
    assert len(found) == 30 and lesson.key("other") not in found
