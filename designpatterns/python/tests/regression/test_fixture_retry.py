"""Regression: every case in fixtures/regression/retry.json.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from microservices.retry import RetryExhaustedError, RetryPolicy
from tests.fixture_loader import load_fixture

pytestmark = pytest.mark.regression

CASES = load_fixture("retry")["cases"]


class Transient(Exception):
    """A retryable failure."""


@pytest.mark.parametrize("case", CASES, ids=lambda c: c["name"])
def test_retry_case(case: dict[str, Any]) -> None:
    cfg, outcomes = case["config"], case["outcomes"]
    delays: list[int] = []
    attempts = 0

    def operation() -> str:
        nonlocal attempts
        index = attempts
        attempts += 1
        # Running past the scripted outcomes counts as a failure, like the reference.
        if index < len(outcomes) and outcomes[index] == "ok":
            return "ok"
        raise Transient(f"attempt {attempts}")

    policy = RetryPolicy(
        max_attempts=cfg["max_attempts"],
        base_delay_ms=cfg["base_delay_ms"],
        multiplier=cfg["multiplier"],
        max_delay_ms=cfg["max_delay_ms"],
        sleeper=delays.append,
    )
    try:
        result = policy.execute(operation)
    except RetryExhaustedError:
        result = "error"
    assert {"result": result, "attempts": attempts, "delays_ms": delays} == case["expected"]
