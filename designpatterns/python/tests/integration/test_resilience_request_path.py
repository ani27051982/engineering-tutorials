"""Integration: rate limiter -> bulkhead -> timeout -> fallback on one request path.

A product page endpoint:

1. the **rate limiter** turns away a client over its limit with 429 and a
   ``Retry-After-Ms`` header, before any work is done;
2. the call to the catalog backend runs inside the ``catalog`` **bulkhead**
   (two slots), so slow catalog calls cannot take threads from anything else;
3. it runs under the request's **deadline** with a per-call timeout;
4. a bulkhead rejection or a timeout is served by the **fallback** chain:
   the last good page for that product, else a generic page.

A **health check** reports the saturated bulkhead as a non-critical DOWN
component, so readiness says DEGRADED (still 200) while the pool is full.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from dataclasses import dataclass, field

import pytest

from microservices.apigateway import Response
from microservices.bulkhead import Bulkhead, BulkheadRegistry
from microservices.fallback import FallbackChain
from microservices.healthcheck import CheckResult, HealthChecker, HealthStatus
from microservices.ratelimiter import RateLimiter
from microservices.timeout import Deadline, SimulatedDownstream
from tests.helpers import FakeClock

pytestmark = pytest.mark.integration

REQUEST_BUDGET_MS = 1000
CATALOG_TIMEOUT_MS = 300


@dataclass
class CatalogBackend:
    """The catalog service: answers after ``latency_ms``; records every call."""

    clock: FakeClock
    latency_ms: int = 50
    calls: list[str] = field(default_factory=list)

    def page(self, product: str, timeout_ms: int) -> str:
        self.calls.append(product)
        return SimulatedDownstream(self.clock, self.latency_ms, f"page:{product}")(timeout_ms)


class ProductPageEndpoint:
    """The composed request path."""

    def __init__(self, clock: FakeClock, backend: CatalogBackend) -> None:
        self.clock = clock
        self.backend = backend
        self.limiter = RateLimiter(capacity=3, refill_per_second=1, clock=clock)
        self.bulkheads = BulkheadRegistry()
        self.catalog: Bulkhead = self.bulkheads.register("catalog", max_concurrent=2, max_queue=0)
        self.pages = FallbackChain(self._primary, lambda: "page:generic")
        self.health = HealthChecker(clock, ttl_ms=0)
        self.health.register("catalog-bulkhead", False, self._bulkhead_check)
        self._deadline: Deadline | None = None

    def _primary(self, product: str) -> str:
        assert self._deadline is not None
        deadline = self._deadline
        return self.catalog.execute(
            lambda: deadline.call(lambda t: self.backend.page(product, t), timeout_ms=CATALOG_TIMEOUT_MS)
        )

    def _bulkhead_check(self) -> CheckResult:
        detail = f"{self.catalog.active_count}/{self.catalog.max_concurrent} active"
        return CheckResult.down(f"saturated: {detail}") if self.catalog.is_saturated else CheckResult.up(detail)

    def handle(self, api_key: str, product: str) -> Response:
        decision = self.limiter.try_acquire(api_key)
        if not decision.allowed:
            return Response(429, "rate limited", {"Retry-After-Ms": str(decision.retry_after_ms)})
        self._deadline = Deadline(self.clock, REQUEST_BUDGET_MS)
        result = self.pages.get(product)
        return Response(200, result.value, {"X-Source": result.source.value})


@pytest.fixture
def endpoint() -> ProductPageEndpoint:
    clock = FakeClock()
    return ProductPageEndpoint(clock, CatalogBackend(clock))


def test_healthy_path_serves_the_primary(endpoint: ProductPageEndpoint) -> None:
    response = endpoint.handle("key-a", "sku-1")
    assert (response.status, response.body, response.headers["X-Source"]) == (200, "page:sku-1", "primary")
    assert endpoint.catalog.active_count == 0  # the slot was given back
    assert endpoint.health.readiness().status is HealthStatus.UP


def test_slow_catalog_times_out_and_the_last_good_page_is_served(endpoint: ProductPageEndpoint) -> None:
    endpoint.handle("key-a", "sku-1")
    endpoint.backend.latency_ms = 5000
    started = endpoint.clock.now
    response = endpoint.handle("key-a", "sku-1")
    assert (response.body, response.headers["X-Source"]) == ("page:sku-1", "cache")
    assert endpoint.clock.now - started == CATALOG_TIMEOUT_MS  # waited only for the timeout
    assert endpoint.handle("key-a", "sku-2").headers["X-Source"] == "default"


def test_saturated_bulkhead_degrades_health_and_falls_back(endpoint: ProductPageEndpoint) -> None:
    endpoint.handle("key-a", "sku-1")
    # Two slow catalog calls from other requests are still in flight.
    endpoint.catalog.acquire("in-flight-1")
    endpoint.catalog.acquire("in-flight-2")
    report = endpoint.health.readiness()
    assert (report.status, report.http_status) == (HealthStatus.DEGRADED, 200)
    assert report.components["catalog-bulkhead"].details == "saturated: 2/2 active"

    calls_before = len(endpoint.backend.calls)
    response = endpoint.handle("key-a", "sku-1")
    assert (response.status, response.headers["X-Source"]) == (200, "cache")
    assert len(endpoint.backend.calls) == calls_before  # rejected before reaching the backend
    assert endpoint.catalog.rejected_count == 1

    endpoint.catalog.release("in-flight-1")
    assert endpoint.health.readiness().status is HealthStatus.UP
    assert endpoint.handle("key-a", "sku-1").headers["X-Source"] == "primary"


def test_rate_limited_client_gets_429_and_never_reaches_the_bulkhead(endpoint: ProductPageEndpoint) -> None:
    for _ in range(3):
        assert endpoint.handle("key-a", "sku-1").status == 200
    calls_before = len(endpoint.backend.calls)
    endpoint.clock.advance(1)
    response = endpoint.handle("key-a", "sku-1")
    assert response.status == 429
    # Three 50 ms backend calls plus 1 ms have refilled 151 of the 1000 milli-tokens needed.
    assert response.headers["Retry-After-Ms"] == "849"
    assert len(endpoint.backend.calls) == calls_before
    assert endpoint.handle("key-b", "sku-1").status == 200  # another client is unaffected
