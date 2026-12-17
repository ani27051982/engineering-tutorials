"""Regression: every case in fixtures/regression/circuitbreaker.json.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from microservices.circuitbreaker import CircuitBreaker, CircuitOpenError
from tests.fixture_loader import load_fixture
from tests.helpers import FakeClock

pytestmark = pytest.mark.regression

CASES = load_fixture("circuitbreaker")["cases"]


class BackendError(Exception):
    """Simulated failure of the protected call."""


@pytest.mark.parametrize("case", CASES, ids=lambda c: c["name"])
def test_circuit_breaker_case(case: dict[str, Any]) -> None:
    clock = FakeClock()
    breaker = CircuitBreaker(case["failure_threshold"], case["reset_timeout_ms"], clock)
    observed = []
    for step in case["steps"]:
        clock.now = step["t"]

        def operation(outcome: str = step["outcome"]) -> str:
            if outcome == "failure":
                raise BackendError("failure")
            return "ok"

        try:
            breaker.call(operation)
            result = "ok"
        except CircuitOpenError:
            result = "rejected"
        except BackendError:
            result = "error"
        observed.append({"result": result, "state": breaker.state.value})
    assert observed == case["expected"]
