"""Integration: one release of the orders service through all five deployment patterns.

1. **Strangler fig**: the monolith answers everything; ``/orders`` is first
   shadowed (no mismatches), then migrated to the new orders service.
2. **Sidecar**: the new service is reached only through its sidecar, which
   adds the token and request ids, retries GETs once and keeps metrics.
3. **Blue/green**: orders v1 runs on blue.
4. **Feature flags**: v2 ships "express shipping" dark behind a flag.
5. **Canary**: a broken v2.0 is rolled back automatically by its first error
   (the sidecar's retry then lands on stable, so the user never sees it);
   the fixed v2.1 is promoted 1 -> 5 -> 25 -> 50 -> 100 %.
6. **Blue/green** cut-over: v2.1 goes to green, the canary is retired, the
   flag is opened, killed, and finally blue/green rolls back to v1.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Callable

import pytest

from microservices.apigateway import Handler, Request, Response
from microservices.bluegreen import GREEN, BlueGreenDeployment
from microservices.canary import CANARY, STABLE, CanaryRelease, CanaryState
from microservices.featureflags import EvaluationContext, FeatureFlags, FlagDefinition
from microservices.sidecar import AUTHORIZATION_HEADER, Sidecar, SidecarConfig
from microservices.stranglerfig import MODERN, StranglerRouter

pytestmark = pytest.mark.integration

USER_HEADER = "X-User-Id"
USERS = [f"user-{i}" for i in range(1, 41)]


def monolith(request: Request) -> Response:
    return Response(200, f"order page {request.path}")


def orders_service(version: str, flags: FeatureFlags | None = None, broken: bool = False) -> Handler:
    """A version of the new orders service; it knows nothing about tokens, retries or metrics."""
    def handler(request: Request) -> Response:
        if request.path == "/health":
            return Response(200, "ok")
        assert request.headers[AUTHORIZATION_HEADER] == "Bearer orders-token"  # added by the sidecar
        if broken:
            return Response(500, f"{version} crashed")
        body = f"order page {request.path}"
        user = request.headers.get(USER_HEADER, "")
        if flags is not None and flags.is_enabled("express-shipping", EvaluationContext(user)):
            body += " +express"
        return Response(200, body)

    return handler


def get(router: StranglerRouter, user: str, path: str = "/orders/42") -> Response:
    return router.handle(Request("GET", path, {USER_HEADER: user}))


def test_release_pipeline() -> None:
    flags = FeatureFlags()
    flags.define(FlagDefinition("express-shipping", allowlist=("user-1",)))
    deployment = BlueGreenDeployment("v1", orders_service("v1"))

    # What the sidecar fronts can be swapped (blue/green, then canary, then
    # blue/green again) without the sidecar or the router noticing.
    entry: list[Callable[[Request], Response]] = [deployment.handle]
    sidecar = Sidecar(lambda request: entry[0](request), SidecarConfig("orders-token", True))
    router = StranglerRouter(monolith, sidecar.handle)
    modern_requests = 0

    # 1. Strangle /orders in: shadow first, then migrate.
    router.shadow("/orders")
    assert get(router, "user-5").body == "order page /orders/42"
    modern_requests += 1
    assert router.mismatches() == []
    router.migrate("/orders")
    assert router.route("/orders/42") == MODERN and router.route("/users/1") == "legacy"

    # 2. A broken v2.0 as a canary: the first canary error rolls it back.
    broken = CanaryRelease(deployment.handle, orders_service("v2.0", flags, broken=True), threshold_per_mille=100)
    entry[0] = lambda request: broken.serve(request.headers.get(USER_HEADER, ""), request)
    assert broken.promote() == 1
    canary_user = next(u for u in USERS if broken.route(u) == CANARY)
    response = get(router, canary_user)
    modern_requests += 1
    # The sidecar retried the GET; by then the canary had rolled itself back.
    assert (response.status, broken.state()) == (200, CanaryState.ROLLED_BACK)
    assert [broken.metrics(CANARY).errors, broken.metrics(STABLE).requests] == [1, 1]

    # 3. The fixed v2.1 goes through every stage with healthy traffic.
    canary = CanaryRelease(deployment.handle, orders_service("v2.1", flags), threshold_per_mille=100, min_requests=5)
    entry[0] = lambda request: canary.serve(request.headers.get(USER_HEADER, ""), request)
    seen_express: set[str] = set()
    while canary.state() is not CanaryState.COMPLETE:
        canary.promote()
        for user in USERS:
            response = get(router, user)
            modern_requests += 1
            assert response.status == 200
            if response.body.endswith("+express"):
                seen_express.add(user)
    assert seen_express == {"user-1"}  # shipped dark: only the allowlisted tester sees it
    assert canary.metrics(CANARY).errors == 0

    # 4. Blue/green cut-over to v2.1 and retire the canary.
    assert deployment.deploy("v2.1", orders_service("v2.1", flags)) == GREEN
    assert deployment.switch_over() == GREEN
    entry[0] = deployment.handle
    flags.set_rollout("express-shipping", 100)
    assert get(router, "user-7").body.endswith("+express")
    flags.kill("express-shipping")
    assert not get(router, "user-1").body.endswith("+express")
    modern_requests += 2

    # 5. Instant rollback to v1 on blue.
    deployment.rollback()
    flags.enable("express-shipping")
    assert get(router, "user-1").body == "order page /orders/42"
    modern_requests += 1

    # The sidecar saw every request to the new service and no error survived.
    [metrics] = sidecar.metrics()
    assert (metrics.route, metrics.count, metrics.errors) == ("GET /orders/42", modern_requests, 0)
    assert get(router, "user-1", "/users/1").body == "order page /users/1"  # never migrated
    assert sidecar.metrics()[0].count == modern_requests
