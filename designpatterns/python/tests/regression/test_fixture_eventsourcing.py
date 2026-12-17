"""Regression: every case in fixtures/regression/eventsourcing.json.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from microservices.eventsourcing import AccountService, EventStore, MoneyDeposited
from tests.fixture_loader import load_fixture

pytestmark = pytest.mark.regression

CASES = load_fixture("eventsourcing")["cases"]


def run(ops: list[list[Any]]) -> list[Any]:
    store = EventStore()
    accounts = AccountService(store)
    calls = {
        "open": accounts.open_account,
        "deposit": accounts.deposit,
        "withdraw": accounts.withdraw,
        "close": accounts.close_account,
        "balance": accounts.balance,
        "version": store.version,
        "history": accounts.history,
        "append_deposit": lambda sid, expected, amount: store.append(sid, expected, [MoneyDeposited(amount)]),
    }
    out: list[Any] = []
    for op, *args in ops:
        try:
            out.append(calls[op](*args))
        except Exception:  # noqa: BLE001
            out.append("error")
    return out


@pytest.mark.parametrize("case", CASES, ids=lambda c: c["name"])
def test_event_sourcing_case(case: dict[str, Any]) -> None:
    assert run(case["ops"]) == case["expected"]
