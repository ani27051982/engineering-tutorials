"""Unit tests for the Health Check pattern (microservices/healthcheck).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from microservices.healthcheck import CheckResult, ComponentHealth, HealthChecker, HealthReport, HealthStatus
from tests.helpers import FakeClock

pytestmark = pytest.mark.unit


class Switch:
    """A check whose answer the test sets; counts how often it ran."""

    def __init__(self) -> None:
        self.result = CheckResult.up("ok")
        self.runs = 0

    def __call__(self) -> CheckResult:
        self.runs += 1
        return self.result


def checker(ttl_ms: int = 0) -> tuple[HealthChecker, Switch, Switch, FakeClock]:
    clock = FakeClock()
    db, recs = Switch(), Switch()
    health = HealthChecker(clock, ttl_ms)
    health.register("database", True, db)
    health.register("recommendations", False, recs)
    return health, db, recs, clock


def test_all_up() -> None:
    health, *_ = checker()
    report = health.readiness()
    assert (report.status, report.http_status) == (HealthStatus.UP, 200)
    assert report.components["database"] == ComponentHealth("database", HealthStatus.UP, True, "ok")


def test_non_critical_down_is_degraded_but_still_200() -> None:
    health, _, recs, _ = checker()
    recs.result = CheckResult.down("engine timeout")
    report = health.readiness()
    assert (report.status, report.http_status) == (HealthStatus.DEGRADED, 200)
    assert report.components["recommendations"].details == "engine timeout"


def test_critical_down_is_503_but_liveness_stays_200() -> None:
    health, db, _, _ = checker()
    db.result = CheckResult.down("connection refused")
    assert health.readiness().http_status == 503
    assert health.liveness() == HealthReport(HealthStatus.UP, 200)
    assert db.runs == 1  # liveness did not run the database check


def test_results_are_cached_for_the_ttl() -> None:
    health, db, _, clock = checker(ttl_ms=1000)
    health.readiness()
    db.result = CheckResult.down("gone")
    clock.advance(999)
    assert health.readiness().status is HealthStatus.UP
    clock.advance(1)
    assert health.readiness().status is HealthStatus.DOWN
    assert db.runs == 2


def test_a_throwing_check_is_down_with_its_message() -> None:
    health = HealthChecker(FakeClock(), 0)

    def broken() -> CheckResult:
        raise RuntimeError("pool exhausted")

    health.register("database", True, broken)
    report = health.readiness()
    assert report.status is HealthStatus.DOWN
    assert "pool exhausted" in report.components["database"].details


def test_broken_process_fails_liveness() -> None:
    alive = [True]
    health = HealthChecker(FakeClock(), 0, lambda: CheckResult.up() if alive[0] else CheckResult.down("deadlock"))
    assert health.liveness().http_status == 200
    alive[0] = False
    assert health.liveness() == HealthReport(HealthStatus.DOWN, 503)


def test_no_components_is_up() -> None:
    assert HealthChecker(FakeClock(), 0).readiness() == HealthReport(HealthStatus.UP, 200, {})


def test_registration_errors() -> None:
    health, *_ = checker()
    with pytest.raises(ValueError):
        health.register("database", False, CheckResult.up)
    with pytest.raises(ValueError):
        health.register("", False, CheckResult.up)
    with pytest.raises(ValueError):
        HealthChecker(FakeClock(), -1)
