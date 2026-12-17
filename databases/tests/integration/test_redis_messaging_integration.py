"""Integration tests for redis/messaging against the real server: pub/sub delivery and consumer-group recovery.

Author: Animesh Kumar Dubey
"""

import os
import time

import pytest
import redis

from conftest import DATABASES_DIR, load_lesson, require

pytestmark = pytest.mark.integration

lesson = load_lesson(DATABASES_DIR / "redis" / "messaging" / "messaging.py")


@pytest.fixture
def r():
    require("redis")
    client = redis.Redis.from_url(os.environ.get("REDIS_URL", lesson.DEFAULT_URL), decode_responses=True)
    lesson.reset(client)
    yield client
    lesson.reset(client)
    client.close()


def test_publish_reaches_subscriber(r):
    chan = lesson.key("chan", "t1")
    ps = lesson.subscribe(r, channels=[chan])
    try:
        assert r.publish(chan, "m1") == 1
        assert lesson.drain(ps, 1) == [("message", None, chan, "m1")]
    finally:
        ps.close()


def test_pattern_subscription(r):
    ps = lesson.subscribe(r, patterns=[lesson.key("chan", "p", "*")])
    try:
        r.publish(lesson.key("chan", "p", "x"), "hi")
        msgs = lesson.drain(ps, 1)
        assert msgs == [("pmessage", lesson.key("chan", "p", "*"), lesson.key("chan", "p", "x"), "hi")]
    finally:
        ps.close()


def test_pubsub_does_not_store_messages(r):
    chan = lesson.key("chan", "lost")
    assert r.publish(chan, "gone") == 0
    ps = lesson.subscribe(r, channels=[chan])
    try:
        assert lesson.drain(ps, 1, timeout=0.3) == []
    finally:
        ps.close()


def test_thread_listener(r):
    chan = lesson.key("chan", "thread")
    got = lesson.listen_in_thread(r, chan, 2, lambda: [r.publish(chan, "a"), r.publish(chan, "b")])
    assert got == ["a", "b"]


def test_consumer_group_flow(r):
    s, g = lesson.key("s"), "g"
    assert lesson.create_group(r, s, g) is True
    assert lesson.create_group(r, s, g) is False
    for i in range(1, 4):
        r.xadd(s, {"i": i}, id=f"{i}-0")
    assert [e for e, _ in lesson.consume(r, s, g, "c1", count=2)] == ["1-0", "2-0"]
    assert [e for e, _ in lesson.consume(r, s, g, "c2")] == ["3-0"]
    assert lesson.ack(r, s, g, "1-0", "3-0") == 2
    assert lesson.pending(r, s, g) == [("2-0", "c1", 1)]
    assert lesson.consume(r, s, g, "c1") == []
    assert [e for e, _ in lesson.consume(r, s, g, "c1", pending=True)] == ["2-0"]


def test_claim_respects_min_idle(r):
    s, g = lesson.key("s"), "g"
    lesson.create_group(r, s, g)
    r.xadd(s, {"i": 1}, id="1-0")
    lesson.consume(r, s, g, "dead")
    assert lesson.claim(r, s, g, "alive", 60_000, "1-0") == []
    time.sleep(0.05)
    assert lesson.claim(r, s, g, "alive", 10, "1-0") == ["1-0"]
    assert lesson.pending(r, s, g) == [("1-0", "alive", 2)]


def test_autoclaim_reports_deleted_entries(r):
    s, g = lesson.key("s"), "g"
    lesson.create_group(r, s, g)
    for i in (1, 2):
        r.xadd(s, {"i": i}, id=f"{i}-0")
    lesson.consume(r, s, g, "dead")
    r.xdel(s, "2-0")
    time.sleep(0.05)
    assert lesson.autoclaim(r, s, g, "alive", 10) == ("0-0", ["1-0"], ["2-0"])


def test_group_start_dollar_skips_history(r):
    s = lesson.key("s")
    r.xadd(s, {"old": 1}, id="1-0")
    lesson.create_group(r, s, "new-only", start_id="$")
    assert lesson.consume(r, s, "new-only", "c") == []
