"""Health Check: tell the platform whether to restart you and whether to send you traffic.

Two different questions, two endpoints:

* **Liveness** (``/health/live``): "is this process itself broken?" A failing
  liveness probe makes the orchestrator *restart* the instance. It must not
  look at dependencies: if the database is down, restarting every instance
  fixes nothing and turns an outage into a restart storm.
* **Readiness** (``/health/ready``): "can this instance serve requests right
  now?" It runs a check per component and aggregates::

      any critical component DOWN      -> DOWN      (HTTP 503: take me out of the load balancer)
      else any component DOWN          -> DEGRADED  (HTTP 200: serve, without the optional feature)
      else                             -> UP        (HTTP 200)

Checks can be expensive (a query, a remote ping) and probes arrive every few
seconds from every load balancer, so each component's result is cached for
``ttl_ms`` on the injected clock. Behaviour matches
``fixtures/regression/healthcheck.json``.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Callable
from dataclasses import dataclass, field
from enum import StrEnum


class HealthStatus(StrEnum):
    """Health of a component or of the whole service (values match the fixtures)."""

    UP = "UP"
    DEGRADED = "DEGRADED"
    DOWN = "DOWN"


@dataclass(frozen=True)
class CheckResult:
    """One check's answer: ``UP`` or ``DOWN`` with free-text details."""

    status: HealthStatus
    details: str = ""

    @staticmethod
    def up(details: str = "") -> CheckResult:
        """A healthy result."""
        return CheckResult(HealthStatus.UP, details)

    @staticmethod
    def down(details: str) -> CheckResult:
        """An unhealthy result; say why in ``details``."""
        return CheckResult(HealthStatus.DOWN, details)


@dataclass(frozen=True)
class ComponentHealth:
    """A component's latest result as shown in a report."""

    name: str
    status: HealthStatus
    critical: bool
    details: str


@dataclass(frozen=True)
class HealthReport:
    """What a probe endpoint returns: overall status, HTTP code and per-component results."""

    status: HealthStatus
    http_status: int
    components: dict[str, ComponentHealth] = field(default_factory=dict)


@dataclass
class _Component:
    critical: bool
    check: Callable[[], CheckResult]
    last: CheckResult | None = None
    checked_at: int = 0


class HealthChecker:
    """Registry of component checks plus the liveness and readiness probes."""

    def __init__(
        self,
        clock: Callable[[], int],
        ttl_ms: int,
        liveness_probe: Callable[[], CheckResult] | None = None,
    ) -> None:
        """Create a checker.

        Args:
            clock: returns the current time in ms.
            ttl_ms: how long a component's result is reused (0 = never cached).
            liveness_probe: answers "is the process itself healthy?"; the
                default always says UP (a process that can answer is alive).

        Raises:
            ValueError: if ``ttl_ms`` is negative.
        """
        if ttl_ms < 0:
            raise ValueError("ttl_ms must be >= 0")
        self._clock = clock
        self._ttl = ttl_ms
        self._liveness_probe = liveness_probe or (lambda: CheckResult.up())
        self._components: dict[str, _Component] = {}

    def register(self, name: str, critical: bool, check: Callable[[], CheckResult]) -> None:
        """Add a component.

        Raises:
            ValueError: on an empty or duplicate name.
        """
        if not name:
            raise ValueError("name must not be empty")
        if name in self._components:
            raise ValueError(f"component {name!r} already registered")
        self._components[name] = _Component(critical, check)

    def liveness(self) -> HealthReport:
        """Run only the liveness probe; never the component checks, never cached."""
        result = _run(self._liveness_probe)
        if result.status is HealthStatus.UP:
            return HealthReport(HealthStatus.UP, 200)
        return HealthReport(HealthStatus.DOWN, 503)

    def readiness(self) -> HealthReport:
        """Run (or reuse) every component check and aggregate the results."""
        now = self._clock()
        components: dict[str, ComponentHealth] = {}
        for name in sorted(self._components):
            component = self._components[name]
            if component.last is None or now - component.checked_at >= self._ttl:
                component.last = _run(component.check)
                component.checked_at = now
            components[name] = ComponentHealth(name, component.last.status, component.critical,
                                               component.last.details)
        down = [c for c in components.values() if c.status is HealthStatus.DOWN]
        if any(c.critical for c in down):
            return HealthReport(HealthStatus.DOWN, 503, components)
        if down:
            # Still 200: the instance can serve its core traffic, so the load
            # balancer should keep it; dashboards see DEGRADED.
            return HealthReport(HealthStatus.DEGRADED, 200, components)
        return HealthReport(HealthStatus.UP, 200, components)


def _run(check: Callable[[], CheckResult | None]) -> CheckResult:
    """Run one check; an exception is a DOWN result, never a crashed endpoint."""
    try:
        result = check()
    except Exception as error:  # noqa: BLE001 - any failure is a health signal, not a crash
        return CheckResult.down(f"check failed: {error}")
    if not isinstance(result, CheckResult):  # forgot its return, or returned True
        return CheckResult.down("check returned nothing")
    if result.status is HealthStatus.DEGRADED:
        # A single check answers UP or DOWN; DEGRADED only describes the aggregate.
        return CheckResult.down(result.details)
    return result


def main() -> None:
    """Demo: liveness vs readiness, critical vs optional components, cached check results.

    Time is a fake millisecond clock, so the result cache is deterministic.

    Run from ``designpatterns/python``::

        python3 -m microservices.healthcheck.health_check
    """
    print("== Health Check ==")
    now = [0]
    state = {"db": True, "cache": True}
    runs = {"db": 0}

    def database() -> CheckResult:
        runs["db"] += 1
        return CheckResult.up("connected") if state["db"] else CheckResult.down("connection refused")

    def cache() -> CheckResult:
        if not state["cache"]:
            raise TimeoutError("redis ping timed out")
        return CheckResult.up()

    checker = HealthChecker(clock=lambda: now[0], ttl_ms=1_000)
    checker.register("database", critical=True, check=database)
    checker.register("cache", critical=False, check=cache)

    def show(label: str, report: HealthReport) -> None:
        parts = ", ".join(f"{c.name}={c.status}" for c in report.components.values())
        print(f"{label} -> {report.status} (HTTP {report.http_status})" + (f" {parts}" if parts else ""))

    show("readiness, all up", checker.readiness())
    # A non-critical component down: still serve traffic, but report DEGRADED.
    state["cache"] = False
    now[0] = 1_000
    show("readiness, cache down", checker.readiness())
    state["db"] = False
    now[0] = 1_500
    show("readiness 500 ms later, db down", checker.readiness())
    print(f"  (database check ran {runs['db']} times: the result is cached for 1000 ms)")
    now[0] = 2_000
    show("readiness at 2000 ms", checker.readiness())
    # Liveness asks only "is the process alive?", so a down database must not restart the pod.
    show("liveness", checker.liveness())
    try:
        checker.register("database", critical=True, check=database)
    except ValueError as exc:
        print(f"register('database') again -> error: {exc}")


if __name__ == "__main__":
    main()
