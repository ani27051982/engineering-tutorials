"""Regression: every case in fixtures/regression/ratelimiter.json.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from dataclasses import asdict
from typing import Any

import pytest

from microservices.ratelimiter import RateLimiter
from tests.fixture_loader import load_fixture
from tests.helpers import FakeClock

pytestmark = pytest.mark.regression

CASES = load_fixture("ratelimiter")["cases"]


@pytest.mark.parametrize("case", CASES, ids=lambda c: c["name"])
def test_ratelimiter_case(case: dict[str, Any]) -> None:
    clock = FakeClock()
    limiter = RateLimiter(case["args"]["capacity"], case["args"]["refill_per_second"], clock)
    observed: list[Any] = []
    for op, t, *args in case["ops"]:
        clock.now = t
        try:
            if op == "try_acquire":
                observed.append(asdict(limiter.try_acquire(*args)))
            else:
                observed.append(limiter.set_override(*args))
        except ValueError:
            observed.append("error")
    assert observed == case["expected"]
