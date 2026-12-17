"""Integration: API gateway -> strangler router -> circuit breaker -> new service.

The gateway fronts the strangler router. The migrated route's new service is
called through a circuit breaker. When the new service fails, the breaker
opens and the gateway answers 503 without calling it; the operator rolls the
route back to the legacy system (200 again), and once the new service is
healthy the route is migrated again and a half-open trial closes the breaker.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from microservices.apigateway import ApiGateway, Request, Response, Router
from microservices.circuitbreaker import BreakerState, CircuitBreaker
from microservices.stranglerfig import StranglerRouter
from tests.helpers import FakeClock

pytestmark = pytest.mark.integration


class NewOrdersService:
    def __init__(self) -> None:
        self.healthy = True
        self.calls = 0

    def __call__(self, request: Request) -> Response:
        self.calls += 1
        if not self.healthy:
            raise ConnectionError("orders-v2 unreachable")
        return Response(200, f"new {request.path}")


def test_breaker_trips_and_the_route_is_rolled_back_to_legacy() -> None:
    clock = FakeClock()
    service = NewOrdersService()
    breaker = CircuitBreaker(failure_threshold=2, reset_timeout_ms=1000, clock=clock)
    router = StranglerRouter(lambda r: Response(200, f"legacy {r.path}"),
                             lambda r: breaker.call(lambda: service(r)))
    gateway = ApiGateway(Router([("/", "shop")]))
    gateway.register_service("shop", router.handle)
    router.migrate("/orders")

    assert gateway.handle(Request("GET", "/orders/1")).body == "new /orders/1"

    service.healthy = False
    assert gateway.handle(Request("GET", "/orders/1")).status == 502
    assert gateway.handle(Request("GET", "/orders/1")).status == 502
    assert breaker.state is BreakerState.OPEN
    calls = service.calls
    assert gateway.handle(Request("GET", "/orders/1")).status == 503  # fail fast, not called
    assert service.calls == calls

    router.rollback("/orders")
    response = gateway.handle(Request("GET", "/orders/1"))
    assert (response.status, response.body) == (200, "legacy /orders/1")
    assert response.headers["X-Request-Id"].startswith("req-")

    service.healthy = True
    clock.advance(1000)
    router.migrate("/orders")
    assert gateway.handle(Request("GET", "/orders/1")).body == "new /orders/1"
    assert breaker.state is BreakerState.CLOSED
