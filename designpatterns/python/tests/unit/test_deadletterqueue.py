"""Unit tests for the Dead Letter Queue (microservices/deadletterqueue).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from microservices.deadletterqueue import (
    DeadLetter,
    DeadLetterQueue,
    Delivery,
    Outcome,
    QueueMessage,
    RetryingConsumer,
    WorkQueue,
)

pytestmark = pytest.mark.unit


def failing_on(*bodies: str):
    def handler(message: QueueMessage) -> None:
        if message.body in bodies:
            raise ValueError(f"bad body {message.body}")

    return handler


def setup(handler, max_attempts: int = 3) -> tuple[WorkQueue, DeadLetterQueue, RetryingConsumer]:
    queue, dlq = WorkQueue(), DeadLetterQueue()
    return queue, dlq, RetryingConsumer(queue, dlq, handler, max_attempts)


def test_success_is_acked() -> None:
    queue, dlq, consumer = setup(failing_on())
    queue.publish("m1", "ok")
    assert consumer.process_next() == Delivery("m1", Outcome.ACKED, 1)
    assert consumer.process_next() is None
    assert consumer.acked() == ["m1"]
    assert dlq.size() == 0


def test_poison_message_is_retried_then_dead_lettered_with_reason() -> None:
    queue, dlq, consumer = setup(failing_on("bad"), max_attempts=2)
    queue.publish("m1", "bad")
    assert consumer.drain() == [Delivery("m1", Outcome.RETRIED, 1), Delivery("m1", Outcome.DEAD_LETTERED, 2)]
    assert dlq.entries() == [DeadLetter("m1", "bad", "bad body bad", 2)]
    assert queue.depth() == 0


def test_retry_goes_to_the_tail() -> None:
    queue, _, consumer = setup(failing_on("bad"))
    queue.publish("m1", "bad")
    queue.publish("m2", "ok")
    queue.publish("m3", "ok")
    ids = [(d.message_id, d.outcome) for d in consumer.drain()]
    assert ids[:3] == [("m1", Outcome.RETRIED), ("m2", Outcome.ACKED), ("m3", Outcome.ACKED)]
    assert consumer.acked() == ["m2", "m3"]


def test_handler_sees_the_current_attempt_number() -> None:
    seen: list[int] = []

    def handler(message: QueueMessage) -> None:
        seen.append(message.attempts)
        if message.attempts < 3:
            raise RuntimeError("not yet")

    queue, dlq, consumer = setup(handler, max_attempts=3)
    queue.publish("m1", "x")
    consumer.drain()
    assert seen == [1, 2, 3]
    assert dlq.size() == 0


def test_redrive_returns_messages_with_a_fresh_budget() -> None:
    broken = {"yes": True}

    def handler(_message: QueueMessage) -> None:
        if broken["yes"]:
            raise RuntimeError("bug")

    queue, dlq, consumer = setup(handler, max_attempts=1)
    queue.publish("m1", "a")
    queue.publish("m2", "b")
    consumer.drain()
    assert dlq.size() == 2
    broken["yes"] = False
    assert dlq.redrive(queue) == 2
    assert dlq.size() == 0
    assert queue.depth() == 2
    assert consumer.drain() == [Delivery("m1", Outcome.ACKED, 1), Delivery("m2", Outcome.ACKED, 1)]
    assert dlq.redrive(queue) == 0


def test_duplicate_publish_is_delivered_twice() -> None:
    queue, _, consumer = setup(failing_on())
    queue.publish("m1", "x")
    queue.publish("m1", "x")
    consumer.drain()
    assert consumer.acked() == ["m1", "m1"]


@pytest.mark.parametrize("max_attempts", [0, -3])
def test_max_attempts_must_be_at_least_one(max_attempts: int) -> None:
    with pytest.raises(ValueError):
        RetryingConsumer(WorkQueue(), DeadLetterQueue(), failing_on(), max_attempts)
