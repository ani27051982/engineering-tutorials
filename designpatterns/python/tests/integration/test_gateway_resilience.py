"""Integration: API gateway -> retry -> circuit breaker -> flaky backend.

Shows how the three microservice patterns compose:

* retry absorbs a single transient failure,
* repeated failures trip the breaker, after which the gateway answers 503
  without touching the backend,
* once the reset timeout passes, one successful trial closes the breaker.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from dataclasses import dataclass

import pytest

from microservices.apigateway import ApiGateway, Request, Response, Router
from microservices.circuitbreaker import BreakerState, CircuitBreaker
from microservices.retry import RetryPolicy
from tests.helpers import FakeClock

pytestmark = pytest.mark.integration


class BackendError(Exception):
    """The inventory backend failed."""


class FlakyBackend:
    """Fails while ``healthy`` is False; counts every call."""

    def __init__(self) -> None:
        self.healthy = True
        self.calls = 0
        self.fail_next = 0

    def __call__(self, request: Request) -> Response:
        self.calls += 1
        if self.fail_next > 0:
            self.fail_next -= 1
            raise BackendError("transient glitch")
        if not self.healthy:
            raise BackendError("inventory down")
        return Response(200, f"stock for {request.path}")


@dataclass
class Rig:
    """Everything a test needs to drive and inspect the composed system."""

    gateway: ApiGateway
    backend: FlakyBackend
    breaker: CircuitBreaker
    clock: FakeClock
    slept: list[int]


@pytest.fixture
def rig() -> Rig:
    clock = FakeClock()
    slept: list[int] = []
    backend = FlakyBackend()
    breaker = CircuitBreaker(failure_threshold=3, reset_timeout_ms=1000, clock=clock)
    # Only BackendError is retried. CircuitOpenError is NOT: retrying a call
    # the breaker just refused would defeat the breaker.
    retry = RetryPolicy(
        max_attempts=2, base_delay_ms=10, multiplier=2, max_delay_ms=100,
        sleeper=slept.append, retry_on=(BackendError,),
    )

    def inventory_service(request: Request) -> Response:
        return retry.execute(lambda: breaker.call(lambda: backend(request)))

    gateway = ApiGateway(Router([("/inventory", "inventory")]))
    gateway.register_service("inventory", inventory_service)
    return Rig(gateway, backend, breaker, clock, slept)


def test_retry_hides_a_single_transient_failure(rig: Rig) -> None:
    gateway, backend, breaker, slept = rig.gateway, rig.backend, rig.breaker, rig.slept
    backend.fail_next = 1
    response = gateway.handle(Request("GET", "/inventory/sku-1"))
    assert response.status == 200
    assert backend.calls == 2
    assert slept == [10]
    assert breaker.state is BreakerState.CLOSED


def test_breaker_opens_then_gateway_answers_503_then_recovers(rig: Rig) -> None:
    gateway, backend, breaker, clock = rig.gateway, rig.backend, rig.breaker, rig.clock
    backend.healthy = False

    # Request 1: two attempts, both fail -> retries exhausted -> 502.
    assert gateway.handle(Request("GET", "/inventory/a")).status == 502
    assert breaker.failure_count == 2

    # Request 2: third failure trips the breaker; the retry's second attempt
    # is refused by the open breaker and not retried -> 503.
    assert gateway.handle(Request("GET", "/inventory/a")).status == 503
    assert breaker.state.value == "OPEN"
    calls_when_opened = backend.calls

    # While open, the backend is not called at all.
    clock.advance(500)
    assert gateway.handle(Request("GET", "/inventory/a")).status == 503
    assert backend.calls == calls_when_opened

    # After the reset timeout the backend has recovered: the trial closes it.
    backend.healthy = True
    clock.advance(500)
    response = gateway.handle(Request("GET", "/inventory/a"))
    assert response.status == 200
    assert breaker.state is BreakerState.CLOSED
