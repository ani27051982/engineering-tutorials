"""Regression: every case in fixtures/regression/observer.json.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from behavioral.observer import EventBus, RecordingSubscriber
from tests.fixture_loader import load_fixture

pytestmark = pytest.mark.regression

CASES = load_fixture("observer")["cases"]


def run_script(ops: list[list[str]]) -> list[str]:
    """Apply the fixture's ops to one bus; subscribers are identified by name."""
    bus, log = EventBus(), list[str]()
    for op in ops:
        if op[0] == "subscribe":
            bus.subscribe(RecordingSubscriber(op[1], log), op[2])
        elif op[0] == "unsubscribe":
            bus.unsubscribe(RecordingSubscriber(op[1], log), op[2])
        elif op[0] == "publish":
            bus.publish(op[1], op[2])
        else:
            raise ValueError(f"unknown op {op[0]!r}")
    return log


@pytest.mark.parametrize("case", CASES, ids=lambda c: c["name"])
def test_observer_case(case: dict[str, Any]) -> None:
    assert run_script(case["ops"]) == case["expected"]
