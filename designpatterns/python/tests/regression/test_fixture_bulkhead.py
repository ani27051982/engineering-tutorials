"""Regression: every case in fixtures/regression/bulkhead.json.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from microservices.bulkhead import BulkheadRegistry
from tests.fixture_loader import load_fixture

pytestmark = pytest.mark.regression

CASES = load_fixture("bulkhead")["cases"]


def apply(registry: BulkheadRegistry, op: str, name: str, args: list[Any]) -> Any:
    """Run one fixture op; the fixture's op names map to the methods and properties."""
    if op == "register":
        registry.register(name, *args)
        return None
    bulkhead = registry.get(name)
    if op == "acquire":
        return bulkhead.acquire(args[0]).value
    if op == "release":
        return bulkhead.release(args[0])
    return {"active": bulkhead.active_count, "queued": bulkhead.queued_count,
            "rejected": bulkhead.rejected_count, "saturated": bulkhead.is_saturated}[op]


@pytest.mark.parametrize("case", CASES, ids=lambda c: c["name"])
def test_bulkhead_case(case: dict[str, Any]) -> None:
    registry, observed = BulkheadRegistry(), []
    for op, name, *args in case["ops"]:
        try:
            observed.append(apply(registry, op, name, args))
        except (ValueError, KeyError):
            observed.append("error")
    assert observed == case["expected"]
