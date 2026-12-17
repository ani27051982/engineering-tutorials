"""Regression: every case in fixtures/regression/idempotentconsumer.json.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from microservices.idempotentconsumer import ConsumerTransaction, IdempotentMessageConsumer, Message
from tests.fixture_loader import load_fixture
from tests.helpers import FakeClock

pytestmark = pytest.mark.regression

CASES = load_fixture("idempotentconsumer")["cases"]


def run(retention_ms: int, ops: list[list[Any]]) -> list[Any]:
    clock = FakeClock()
    fail_next = {"armed": False}

    def billing(message: Message, tx: ConsumerTransaction) -> None:
        account, amount_text = message.body.split(":")
        amount = int(amount_text)
        if amount <= 0:
            raise ValueError("amount must be positive")
        tx.put(account, tx.get(account) + amount)
        # Fails *after* writing, so a consumer without rollback would leak the write.
        if fail_next["armed"]:
            fail_next["armed"] = False
            raise RuntimeError("ledger write failed")

    consumer = IdempotentMessageConsumer(billing, clock, retention_ms)
    calls = {
        "handle": lambda mid, body: consumer.handle(Message(mid, body)),
        "fail_next": lambda: fail_next.update(armed=True),
        "balance": consumer.value,
        "advance": clock.advance,
        "remembered": consumer.remembered,
        "duplicates": consumer.duplicates,
    }
    out: list[Any] = []
    for op, *args in ops:
        try:
            out.append(calls[op](*args))
        except Exception:  # noqa: BLE001
            out.append("error")
    return out


@pytest.mark.parametrize("case", CASES, ids=lambda c: c["name"])
def test_idempotent_consumer_case(case: dict[str, Any]) -> None:
    assert run(case["retention_ms"], case["ops"]) == case["expected"]
