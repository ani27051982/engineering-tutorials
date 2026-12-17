"""Regression: every case in fixtures/regression/timeout.json.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from microservices.timeout import CallTimeoutError, Deadline, DeadlineExceededError, SimulatedDownstream
from tests.fixture_loader import load_fixture
from tests.helpers import FakeClock

pytestmark = pytest.mark.regression

CASES = load_fixture("timeout")["cases"]


@pytest.mark.parametrize("case", CASES, ids=lambda c: c["name"])
def test_timeout_case(case: dict[str, Any]) -> None:
    clock = FakeClock()
    deadline = Deadline(clock, case["budget_ms"])
    observed = []
    for call in case["calls"]:
        downstream = SimulatedDownstream(clock, call["duration_ms"], call["service"])
        given = [0]

        def recording(timeout_ms: int, target: SimulatedDownstream[str] = downstream) -> str:
            given[0] = timeout_ms
            return target(timeout_ms)

        try:
            deadline.call(recording, call.get("timeout_ms"))
            result = "ok"
        except CallTimeoutError:
            result = "timeout"
        except DeadlineExceededError:
            result = "skipped"
        observed.append({"result": result, "timeout_ms": given[0], "remaining_ms": deadline.remaining_ms()})
    assert observed == case["expected"]
