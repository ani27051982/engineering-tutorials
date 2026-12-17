"""Regression: every case in fixtures/regression/saga.json.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from microservices.saga import Saga, SagaStep
from tests.fixture_loader import load_fixture

pytestmark = pytest.mark.regression

CASES = load_fixture("saga")["cases"]


def make_step(name: str, fail: bool) -> SagaStep:
    def action() -> None:
        if fail:
            raise RuntimeError(f"{name} failed")

    return SagaStep(name, action, lambda: None)


@pytest.mark.parametrize("case", CASES, ids=lambda c: c["name"])
def test_saga_case(case: dict[str, Any]) -> None:
    result = Saga([make_step(s["name"], s["fail"]) for s in case["steps"]]).run()
    assert {"status": result.status.value, "log": result.log} == case["expected"]
