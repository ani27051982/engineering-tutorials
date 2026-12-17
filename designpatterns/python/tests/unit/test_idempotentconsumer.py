"""Unit tests for the Idempotent Consumer (microservices/idempotentconsumer).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from microservices.idempotentconsumer import (
    ConsumerTransaction,
    IdempotentMessageConsumer,
    Message,
    RecordFirstConsumer,
)
from tests.helpers import FakeClock

pytestmark = pytest.mark.unit


def credit(message: Message, tx: ConsumerTransaction) -> None:
    account, amount = message.body.split(":")
    tx.put(account, tx.get(account) + int(amount))


def test_duplicate_is_skipped() -> None:
    consumer = IdempotentMessageConsumer(credit, FakeClock(), 1000)
    assert consumer.handle(Message("m1", "a:5")) is True
    assert consumer.handle(Message("m1", "a:5")) is False
    assert consumer.value("a") == 5
    assert consumer.duplicates() == 1


def test_transaction_reads_its_own_writes() -> None:
    def twice(_message: Message, tx: ConsumerTransaction) -> None:
        tx.put("a", tx.get("a") + 1)
        tx.put("a", tx.get("a") + 1)

    consumer = IdempotentMessageConsumer(twice, FakeClock(), 1000)
    consumer.handle(Message("m1", ""))
    assert consumer.value("a") == 2


def test_failure_rolls_back_and_does_not_record_the_id() -> None:
    attempts = {"n": 0}

    def flaky(message: Message, tx: ConsumerTransaction) -> None:
        credit(message, tx)
        attempts["n"] += 1
        if attempts["n"] == 1:
            raise RuntimeError("boom")

    consumer = IdempotentMessageConsumer(flaky, FakeClock(), 1000)
    with pytest.raises(RuntimeError):
        consumer.handle(Message("m1", "a:5"))
    assert (consumer.value("a"), consumer.remembered()) == (0, 0)
    assert consumer.handle(Message("m1", "a:5")) is True
    assert consumer.value("a") == 5


def test_ids_expire_after_the_retention_window() -> None:
    clock = FakeClock()
    consumer = IdempotentMessageConsumer(credit, clock, 100)
    consumer.handle(Message("m1", "a:1"))
    clock.advance(99)
    assert consumer.handle(Message("m1", "a:1")) is False  # duplicates do not refresh the time
    clock.advance(1)
    assert consumer.remembered() == 0
    assert consumer.handle(Message("m1", "a:1")) is True  # too late: processed again
    assert consumer.value("a") == 2


def test_expiry_keeps_fresh_ids() -> None:
    clock = FakeClock()
    consumer = IdempotentMessageConsumer(credit, clock, 100)
    for i in range(5):
        consumer.handle(Message(f"m{i}", "a:1"))
        clock.advance(30)
    # now = 150: m0 (t=0) and m1 (t=30) are 100+ old; m2 (t=60) is 90 old.
    assert consumer.remembered() == 3


@pytest.mark.parametrize("retention", [0, -1])
def test_retention_must_be_positive(retention: int) -> None:
    with pytest.raises(ValueError):
        IdempotentMessageConsumer(credit, FakeClock(), retention)


def test_record_first_consumer_loses_the_effect() -> None:
    calls = {"n": 0}

    def flaky(message: Message, tx: ConsumerTransaction) -> None:
        calls["n"] += 1
        if calls["n"] == 1:
            raise RuntimeError("boom")
        credit(message, tx)

    buggy = RecordFirstConsumer(flaky)
    with pytest.raises(RuntimeError):
        buggy.handle(Message("m1", "a:5"))
    assert buggy.handle(Message("m1", "a:5")) is False
    assert buggy.value("a") == 0
    assert buggy.handle(Message("m2", "a:5")) is True
    assert buggy.value("a") == 5
