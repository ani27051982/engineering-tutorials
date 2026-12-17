"""Regression: every case in fixtures/regression/deadletterqueue.json.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from microservices.deadletterqueue import DeadLetterQueue, Delivery, QueueMessage, RetryingConsumer, WorkQueue
from tests.fixture_loader import load_fixture

pytestmark = pytest.mark.regression

FIXTURE = load_fixture("deadletterqueue")


def encode(delivery: Delivery | None) -> dict[str, Any] | None:
    if delivery is None:
        return None
    return {"id": delivery.message_id, "outcome": delivery.outcome.value, "attempt": delivery.attempt}


def run(max_attempts: int, ops: list[list[Any]]) -> list[Any]:
    queue, dlq = WorkQueue(), DeadLetterQueue()
    fixed = {"done": False}

    def handler(message: QueueMessage) -> None:
        if message.body.startswith("poison") and not fixed["done"]:
            raise ValueError(f"cannot process {message.body}")
        if message.body.startswith("flaky:") and message.attempts <= int(message.body.split(":")[1]):
            raise RuntimeError("temporary failure")

    consumer = RetryingConsumer(queue, dlq, handler, max_attempts)
    calls = {
        "publish": queue.publish,
        "process": lambda: encode(consumer.process_next()),
        "drain": lambda: [encode(d) for d in consumer.drain()],
        "dead_letters": lambda: [
            {"id": d.message_id, "body": d.body, "reason": d.reason, "attempts": d.attempts} for d in dlq.entries()
        ],
        "deploy_fix": lambda: fixed.update(done=True),
        "redrive": lambda: dlq.redrive(queue),
        "depth": queue.depth,
        "processed": consumer.acked,
    }
    out: list[Any] = []
    for op, *args in ops:
        try:
            out.append(calls[op](*args))
        except Exception:  # noqa: BLE001
            out.append("error")
    return out


@pytest.mark.parametrize("case", FIXTURE["cases"], ids=lambda c: c["name"])
def test_dead_letter_queue_case(case: dict[str, Any]) -> None:
    assert run(case["max_attempts"], case["ops"]) == case["expected"]


@pytest.mark.parametrize("max_attempts", FIXTURE["invalid_max_attempts"])
def test_invalid_max_attempts(max_attempts: int) -> None:
    with pytest.raises(ValueError):
        RetryingConsumer(WorkQueue(), DeadLetterQueue(), lambda _m: None, max_attempts)

