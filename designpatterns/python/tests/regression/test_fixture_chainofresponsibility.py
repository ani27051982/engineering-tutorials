"""Regression: every case in fixtures/regression/chainofresponsibility.json.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from behavioral.chainofresponsibility import Approver, InvalidAmountError, default_chain
from tests.fixture_loader import load_fixture

pytestmark = pytest.mark.regression

FIXTURE = load_fixture("chainofresponsibility")


def test_chain_order_and_limits_match_the_fixture() -> None:
    handlers: list[Approver] = []
    handler: Approver | None = default_chain()
    while handler is not None:
        handlers.append(handler)
        handler = handler.next_handler()
    assert [h.name for h in handlers] == FIXTURE["order"]
    assert {h.name: h.limit_cents for h in handlers} == FIXTURE["limits"]


@pytest.mark.parametrize("case", FIXTURE["cases"], ids=lambda c: c["name"])
def test_chainofresponsibility_case(case: dict[str, Any]) -> None:
    try:
        result = default_chain().approve(case["inputs"]["amount_cents"])
        actual: Any = {"approved_by": result.approved_by, "path": list(result.path)}
    except InvalidAmountError:
        actual = "error"
    assert actual == case["expected"]
