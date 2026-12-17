"""Regression: every case in fixtures/regression/fallback.json.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Callable
from typing import Any

import pytest

from microservices.fallback import FallbackChain, NoFallbackLeftError
from tests.fixture_loader import load_fixture

pytestmark = pytest.mark.regression

CASES = load_fixture("fallback")["cases"]


@pytest.mark.parametrize("case", CASES, ids=lambda c: c["name"])
def test_fallback_case(case: dict[str, Any]) -> None:
    current: dict[str, Any] = {}

    def primary(_key: str) -> str:
        if current["primary"] != "ok":
            raise ConnectionError("engine down")
        return str(current["value"])

    default: Callable[[], str] | None = None
    if case["default"] is not None:
        default = lambda: str(case["default"])  # noqa: E731
    chain = FallbackChain(primary, default)
    observed: list[Any] = []
    for request in case["requests"]:
        current = request
        try:
            result = chain.get(request["key"])
            observed.append({"value": result.value, "source": result.source.value})
        except NoFallbackLeftError:
            observed.append("error")
    assert observed == case["expected"]
