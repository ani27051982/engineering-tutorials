"""Unit tests for the Sidecar pattern (microservices/sidecar).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from microservices.apigateway import REQUEST_ID_HEADER, Request, Response
from microservices.sidecar import AUTHORIZATION_HEADER, RouteMetrics, Sidecar, SidecarConfig

pytestmark = pytest.mark.unit


class OrdersApp:
    """The application: business logic only, no auth, ids, retries or metrics."""

    def __init__(self, statuses: list[int] | None = None) -> None:
        self.statuses = list(statuses or [])
        self.seen: list[Request] = []

    def __call__(self, request: Request) -> Response:
        self.seen.append(request)
        status = self.statuses.pop(0) if self.statuses else 200
        return Response(status, f"orders for {request.path}")


def test_adds_bearer_token_and_request_id() -> None:
    app = OrdersApp()
    response = Sidecar(app, SidecarConfig("s3cret")).handle(Request("GET", "/orders"))
    assert app.seen[0].headers == {REQUEST_ID_HEADER: "req-1", AUTHORIZATION_HEADER: "Bearer s3cret"}
    assert (response.status, response.headers[REQUEST_ID_HEADER]) == (200, "req-1")


def test_platform_token_replaces_a_client_authorization_header() -> None:
    app = OrdersApp()
    Sidecar(app, SidecarConfig("platform")).handle(Request("GET", "/", {"authorization": "Bearer forged"}))
    assert app.seen[0].headers[AUTHORIZATION_HEADER] == "Bearer platform"
    assert "authorization" not in app.seen[0].headers


def test_empty_token_passes_headers_through() -> None:
    app = OrdersApp()
    Sidecar(app, SidecarConfig("")).handle(Request("GET", "/", {"Authorization": "Bearer user"}))
    assert app.seen[0].headers["Authorization"] == "Bearer user"


def test_injected_request_ids_and_client_ids() -> None:
    ids = iter(["a", "b"])
    sidecar = Sidecar(OrdersApp(), SidecarConfig(), request_ids=lambda: next(ids))
    assert sidecar.handle(Request("GET", "/")).headers[REQUEST_ID_HEADER] == "a"
    assert sidecar.handle(Request("GET", "/", {REQUEST_ID_HEADER: "client"})).headers[REQUEST_ID_HEADER] == "client"
    assert sidecar.handle(Request("GET", "/")).headers[REQUEST_ID_HEADER] == "b"


def test_get_is_retried_once_then_gives_up() -> None:
    app = OrdersApp([500, 503, 200])
    response = Sidecar(app, SidecarConfig()).handle(Request("GET", "/orders"))
    assert response.status == 503
    assert len(app.seen) == 2


def test_retry_can_be_switched_off() -> None:
    app = OrdersApp([500, 200])
    assert Sidecar(app, SidecarConfig(retry_idempotent=False)).handle(Request("GET", "/")).status == 500
    assert len(app.seen) == 1


def test_a_crashing_app_becomes_502_and_a_get_is_retried() -> None:
    calls: list[int] = []

    def crashing(_request: Request) -> Response:
        calls.append(1)
        raise RuntimeError("db down")

    sidecar = Sidecar(crashing, SidecarConfig())
    response = sidecar.handle(Request("GET", "/orders"))
    assert (response.status, response.body, len(calls)) == (502, "app error: db down", 2)
    assert sidecar.metrics() == [RouteMetrics("GET /orders", 1, 1)]


def test_metrics_and_log_per_route() -> None:
    sidecar = Sidecar(OrdersApp([200, 500, 201]), SidecarConfig(retry_idempotent=False))
    for method, path in [("GET", "/b"), ("GET", "/a"), ("POST", "/a")]:
        sidecar.handle(Request(method, path))
    assert sidecar.metrics() == [RouteMetrics("GET /a", 1, 1), RouteMetrics("GET /b", 1, 0),
                                 RouteMetrics("POST /a", 1, 0)]
    assert sidecar.log() == ["req-1 GET /b -> 200 attempts=1", "req-2 GET /a -> 500 attempts=1",
                             "req-3 POST /a -> 201 attempts=1"]


def test_reconfigure_changes_concerns_not_the_app() -> None:
    app = OrdersApp()
    sidecar = Sidecar(app, SidecarConfig("old"))
    sidecar.handle(Request("GET", "/"))
    sidecar.reconfigure(SidecarConfig("new"))
    sidecar.handle(Request("GET", "/"))
    assert [r.headers[AUTHORIZATION_HEADER] for r in app.seen] == ["Bearer old", "Bearer new"]
    assert sidecar.config() == SidecarConfig("new")


def test_log_and_metrics_are_copies() -> None:
    sidecar = Sidecar(OrdersApp(), SidecarConfig())
    sidecar.handle(Request("GET", "/"))
    sidecar.log().clear()
    assert len(sidecar.log()) == 1
