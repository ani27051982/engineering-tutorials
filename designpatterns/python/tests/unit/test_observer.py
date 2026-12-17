"""Unit tests for the Observer pattern (behavioral/observer).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from behavioral.observer import CallbackSubscriber, EventBus, RecordingSubscriber

pytestmark = pytest.mark.unit


def test_delivery_in_subscription_order() -> None:
    bus, log = EventBus(), list[str]()
    bus.subscribe(RecordingSubscriber("b", log), "t")
    bus.subscribe(RecordingSubscriber("a", log), "t")
    assert bus.publish("t", "hi") == 2
    assert log == ["b:hi", "a:hi"]


def test_duplicate_subscribe_is_ignored() -> None:
    bus, log = EventBus(), list[str]()
    sub = RecordingSubscriber("a", log)
    assert bus.subscribe(sub, "t") is True
    assert bus.subscribe(sub, "t") is False
    bus.publish("t", "m")
    assert log == ["a:m"]


def test_same_subscriber_on_two_topics() -> None:
    bus, log = EventBus(), list[str]()
    sub = RecordingSubscriber("a", log)
    bus.subscribe(sub, "x")
    bus.subscribe(sub, "y")
    bus.publish("x", 1)
    bus.publish("y", 2)
    assert log == ["a:1", "a:2"]


def test_unsubscribe_unknown_is_a_noop() -> None:
    bus = EventBus()
    assert bus.unsubscribe(RecordingSubscriber("ghost", []), "t") is False


def test_publish_without_subscribers_delivers_nothing() -> None:
    assert EventBus().publish("nobody-listens", "m") == 0


def test_subscribers_lists_names_in_order() -> None:
    bus = EventBus()
    bus.subscribe(RecordingSubscriber("a", []), "t")
    bus.subscribe(RecordingSubscriber("b", []), "t")
    assert bus.subscribers("t") == ["a", "b"]


def test_callback_subscriber_receives_topic_and_message() -> None:
    received: list[tuple[str, Any]] = []
    bus = EventBus()
    bus.subscribe(CallbackSubscriber("cb", lambda topic, msg: received.append((topic, msg))), "t")
    bus.publish("t", {"id": 1})
    assert received == [("t", {"id": 1})]


def test_subscriber_error_propagates_to_publisher() -> None:
    def boom(_topic: str, _msg: Any) -> None:
        raise RuntimeError("handler failed")

    bus = EventBus()
    bus.subscribe(CallbackSubscriber("bad", boom), "t")
    with pytest.raises(RuntimeError):
        bus.publish("t", "m")
