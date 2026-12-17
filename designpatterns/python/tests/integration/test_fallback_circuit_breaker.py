"""Integration: fallback chain over the existing circuit breaker (and retry), plus a health check.

The recommendations primary is ``retry -> circuit breaker -> engine``. While
the engine is down the breaker opens, the fallback serves each user's last
known good recommendations without touching the engine, and readiness
reports the open breaker as a DEGRADED (non-critical) component. After the
reset timeout one successful trial closes the breaker and fresh results flow
again.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from microservices.circuitbreaker import BreakerState, CircuitBreaker, CircuitOpenError
from microservices.fallback import FallbackChain, FallbackSource
from microservices.healthcheck import CheckResult, HealthChecker, HealthStatus
from microservices.retry import RetryPolicy
from tests.helpers import FakeClock

pytestmark = pytest.mark.integration


class EngineDown(Exception):
    """The recommendation engine failed."""


class Engine:
    def __init__(self) -> None:
        self.healthy = True
        self.calls = 0

    def recommend(self, user: str) -> str:
        self.calls += 1
        if not self.healthy:
            raise EngineDown("engine unavailable")
        return f"recs-{user}-{self.calls}"


def test_open_breaker_is_served_by_the_fallback_and_reported_as_degraded() -> None:
    clock, slept, engine = FakeClock(), list[int](), Engine()
    breaker = CircuitBreaker(failure_threshold=2, reset_timeout_ms=1000, clock=clock)
    # Retry only real engine failures: an open breaker is not worth retrying.
    retry = RetryPolicy(max_attempts=2, base_delay_ms=10, max_delay_ms=10, sleeper=slept.append,
                        retry_on=(EngineDown,))
    chain = FallbackChain(lambda user: retry.execute(lambda: breaker.call(lambda: engine.recommend(user))),
                          lambda: "bestsellers")
    health = HealthChecker(clock, ttl_ms=0)
    health.register(
        "recommendations-breaker", False,
        lambda: CheckResult.down("circuit open") if breaker.state is BreakerState.OPEN else CheckResult.up(),
    )

    first = chain.get("u1")
    assert first.source is FallbackSource.PRIMARY

    engine.healthy = False
    # Two retried failures trip the breaker; the user still gets their last good list.
    assert chain.get("u1").value == first.value
    assert breaker.state is BreakerState.OPEN
    assert health.readiness().status is HealthStatus.DEGRADED

    calls_when_open = engine.calls
    assert chain.get("u1").source is FallbackSource.CACHE
    assert chain.get("u2").source is FallbackSource.DEFAULT
    assert engine.calls == calls_when_open  # the breaker kept the engine untouched

    with pytest.raises(CircuitOpenError):
        breaker.call(lambda: engine.recommend("probe"))

    engine.healthy = True
    clock.advance(1000)
    fresh = chain.get("u1")
    assert fresh.source is FallbackSource.PRIMARY and fresh.value != first.value
    assert health.readiness().status is HealthStatus.UP
    assert slept == [10]
