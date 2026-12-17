"""Regression: every case in fixtures/regression/healthcheck.json.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from microservices.healthcheck import CheckResult, HealthChecker, HealthReport
from tests.fixture_loader import load_fixture
from tests.helpers import FakeClock

pytestmark = pytest.mark.regression

CASES = load_fixture("healthcheck")["cases"]


class ScriptedCheck:
    """Answers whatever the fixture's ``set`` op said; ``THROW`` raises."""

    def __init__(self) -> None:
        self.answer = "UP"
        self.runs = 0

    def __call__(self) -> CheckResult:
        self.runs += 1
        if self.answer == "THROW":
            raise RuntimeError("check crashed")
        return CheckResult.up() if self.answer == "UP" else CheckResult.down("scripted")


def encode(report: HealthReport, with_components: bool) -> dict[str, Any]:
    out: dict[str, Any] = {"status": report.status.value, "http_status": report.http_status}
    if with_components:
        out["components"] = {name: c.status.value for name, c in report.components.items()}
    return out


@pytest.mark.parametrize("case", CASES, ids=lambda c: c["name"])
def test_healthcheck_case(case: dict[str, Any]) -> None:
    clock, live = FakeClock(), [True]
    health = HealthChecker(clock, case["ttl_ms"], lambda: CheckResult.up() if live[0] else CheckResult.down("broken"))
    checks: dict[str, ScriptedCheck] = {}
    for name, critical in case["components"]:
        checks[name] = ScriptedCheck()
        health.register(name, critical, checks[name])
    observed: list[Any] = []
    for op, *args in case["ops"]:
        if op == "set":
            checks[args[0]].answer = args[1]
            observed.append(None)
        elif op == "set_live":
            live[0] = args[0]
            observed.append(None)
        elif op == "runs":
            observed.append(checks[args[0]].runs)
        else:
            clock.now = args[0]
            report = health.readiness() if op == "readiness" else health.liveness()
            observed.append(encode(report, op == "readiness"))
    assert observed == case["expected"]
