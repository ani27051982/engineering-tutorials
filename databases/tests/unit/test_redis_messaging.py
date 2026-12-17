"""Unit tests for redis/messaging: reply parsing of the stream helpers, no server needed.

Author: Animesh Kumar Dubey
"""

import pytest

from conftest import DATABASES_DIR, load_lesson

pytestmark = pytest.mark.unit

lesson = load_lesson(DATABASES_DIR / "redis" / "messaging" / "messaging.py")


class FakeStreams:
    def __init__(self):
        self.calls = []

    def xreadgroup(self, group, consumer, streams, count=None):
        self.calls.append(streams)
        return [["s", [("1-0", {"a": "1"})]]] if list(streams.values()) == [">"] else []

    def xautoclaim(self, *args, **kwargs):
        return ["0-0", [("2-0", {"a": "2"}), ("3-0", {"a": "3"})], ["4-0"]]

    def xpending_range(self, *args, **kwargs):
        return [{"message_id": "2-0", "consumer": "c1", "time_since_delivered": 1234, "times_delivered": 3}]


def test_consume_reads_new_with_gt_and_pending_with_zero():
    fake = FakeStreams()
    assert lesson.consume(fake, "s", "g", "c") == [("1-0", {"a": "1"})]
    assert lesson.consume(fake, "s", "g", "c", pending=True) == []
    assert fake.calls == [{"s": ">"}, {"s": "0"}]


def test_autoclaim_splits_cursor_claimed_and_deleted():
    assert lesson.autoclaim(FakeStreams(), "s", "g", "c", 10) == ("0-0", ["2-0", "3-0"], ["4-0"])


def test_pending_drops_the_idle_time():
    assert lesson.pending(FakeStreams(), "s", "g") == [("2-0", "c1", 3)]


def test_channels_use_the_lesson_prefix():
    assert lesson.key("chan", "news") == "t:messaging:chan:news"
