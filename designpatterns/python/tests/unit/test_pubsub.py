"""Unit tests for the Publish-Subscribe pattern (microservices/pubsub).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from microservices.pubsub import (
    DuplicateSubscriptionError,
    InvalidTopicError,
    PubSubBroker,
    UnknownSubscriptionError,
    topic_matches,
)
from tests.helpers import FakeClock

pytestmark = pytest.mark.unit


@pytest.fixture
def clock() -> FakeClock:
    return FakeClock()


@pytest.fixture
def broker(clock: FakeClock) -> PubSubBroker:
    return PubSubBroker(visibility_timeout_ms=1000, clock=clock)


@pytest.mark.parametrize(
    ("pattern", "topic", "expected"),
    [
        ("orders.created", "orders.created", True),
        ("orders.*", "orders.created", True),
        ("orders.*", "orders", False),
        ("orders.*", "orders.created.eu", False),
        ("*.created", "payments.created", True),
        ("*", "orders", True),
        ("orders.created", "orders.cancelled", False),
    ],
)
def test_topic_matches(pattern: str, topic: str, expected: bool) -> None:
    assert topic_matches(pattern, topic) is expected


def test_each_subscription_gets_its_own_copy(broker: PubSubBroker) -> None:
    broker.subscribe("billing", "orders.created")
    broker.subscribe("email", "orders.*")
    assert broker.publish("orders.created", "o-1") == "m1"
    assert [m.payload for m in broker.poll("billing", 5)] == ["o-1"]
    assert broker.ack("billing", "m1") is True
    assert broker.pending_count("billing") == 0
    assert broker.pending_count("email") == 1


def test_message_without_subscribers_is_dropped(broker: PubSubBroker) -> None:
    assert broker.publish("nobody.listens", "x") == "m1"
    broker.subscribe("late", "nobody.listens")
    assert broker.poll("late", 5) == []


def test_unacked_message_comes_back_after_the_visibility_timeout(broker: PubSubBroker, clock: FakeClock) -> None:
    broker.subscribe("s", "t")
    broker.publish("t", "x")
    first = broker.poll("s", 1)
    assert first[0].attempt == 1
    clock.advance(999)
    assert broker.poll("s", 1) == []
    clock.advance(1)
    again = broker.poll("s", 1)
    assert (again[0].id, again[0].attempt) == ("m1", 2)


def test_ack_only_for_delivered_messages(broker: PubSubBroker) -> None:
    broker.subscribe("s", "t")
    broker.publish("t", "x")
    assert broker.ack("s", "m1") is False  # never delivered
    broker.poll("s", 1)
    assert broker.ack("s", "m1") is True
    assert broker.ack("s", "m1") is False  # already acknowledged
    assert broker.ack("s", "m42") is False


def test_late_ack_after_redelivery_is_still_accepted_once(broker: PubSubBroker, clock: FakeClock) -> None:
    broker.subscribe("s", "t")
    broker.publish("t", "x")
    broker.poll("s", 1)
    clock.advance(1000)
    assert broker.ack("s", "m1") is True  # the slow consumer finished after all
    assert broker.poll("s", 1) == []


def test_poll_takes_oldest_first_and_respects_max(broker: PubSubBroker) -> None:
    broker.subscribe("s", "jobs.*")
    for name in "abc":
        broker.publish(f"jobs.{name}", name)
    assert [m.payload for m in broker.poll("s", 2)] == ["a", "b"]
    assert [m.payload for m in broker.poll("s", 2)] == ["c"]
    assert broker.poll("s", 2) == []


@pytest.mark.parametrize("bad", ["", "orders.", ".orders", "orders..created", "orders.cr*", "or*ders"])
def test_invalid_patterns_are_rejected(broker: PubSubBroker, bad: str) -> None:
    with pytest.raises(InvalidTopicError):
        broker.subscribe("s", bad)


@pytest.mark.parametrize("bad", ["", "orders.*", "*", "a..b"])
def test_invalid_topics_are_rejected(broker: PubSubBroker, bad: str) -> None:
    with pytest.raises(InvalidTopicError):
        broker.publish(bad, "x")


def test_subscription_errors(broker: PubSubBroker) -> None:
    broker.subscribe("s", "t")
    with pytest.raises(DuplicateSubscriptionError):
        broker.subscribe("s", "u")
    with pytest.raises(ValueError):
        broker.poll("s", 0)
    for call in (lambda: broker.poll("x", 1), lambda: broker.ack("x", "m1"), lambda: broker.pending_count("x")):
        with pytest.raises(UnknownSubscriptionError):
            call()
    assert broker.unsubscribe("s") is True
    assert broker.unsubscribe("s") is False


def test_visibility_timeout_must_be_positive(clock: FakeClock) -> None:
    with pytest.raises(ValueError):
        PubSubBroker(0, clock)
