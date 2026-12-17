"""Regression: every case in fixtures/regression/pubsub.json.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import dataclasses
from typing import Any

import pytest

from microservices.pubsub import PubSubBroker
from tests.fixture_loader import load_fixture
from tests.helpers import FakeClock

pytestmark = pytest.mark.regression

CASES = load_fixture("pubsub")["cases"]


def run(timeout_ms: int, ops: list[list[Any]]) -> list[Any]:
    clock = FakeClock()
    broker = PubSubBroker(timeout_ms, clock)
    out: list[Any] = []
    for op, *args in ops:
        try:
            if op == "advance":
                clock.advance(args[0])
                out.append(None)
            elif op == "poll":
                out.append([dataclasses.asdict(m) for m in broker.poll(*args)])
            else:
                out.append(getattr(broker, op)(*args))
        except (LookupError, ValueError):
            out.append("error")
    return out


@pytest.mark.parametrize("case", CASES, ids=[c["name"] for c in CASES])
def test_pubsub_case(case: dict[str, Any]) -> None:
    assert run(case["visibility_timeout_ms"], case["ops"]) == case["expected"]
