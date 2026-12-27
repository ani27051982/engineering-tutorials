"""Unit tests for the API Gateway pattern (microservices/apigateway).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from microservices.apigateway import REQUEST_ID_HEADER, ApiGateway, Handler, Request, Response, Router
from microservices.circuitbreaker import CircuitOpenError

pytestmark = pytest.mark.unit


def echo(service: str) -> Handler:
    """A fake service that echoes its name, the path and the request id it saw."""

    def handler(request: Request) -> Response:
        return Response(200, f"{service} {request.path} {request.headers[REQUEST_ID_HEADER]}")

    return handler


def make_gateway() -> ApiGateway:
    router = Router([("/users", "users"), ("/users/admin", "admin"), ("/", "web")])
    gateway = ApiGateway(router)
    for name in ("users", "admin", "web"):
        gateway.register_service(name, echo(name))
    return gateway


@pytest.mark.parametrize(
    ("path", "service"),
    [
        ("/users", "users"),
        ("/users/7", "users"),
        ("/users/admin/x", "admin"),
        ("/usersx", "web"),  # not a segment boundary -> falls to the catch-all
        ("/", "web"),
    ],
)
def test_router_longest_segment_prefix(path: str, service: str) -> None:
    router = Router([("/users", "users"), ("/users/admin", "admin"), ("/", "web")])
    assert router.resolve(path) == service


def test_router_without_root_returns_none() -> None:
    assert Router([("/users", "users")]).resolve("/about") is None


def test_router_ignores_trailing_slash_in_prefix() -> None:
    router = Router([("/orders/", "orders")])
    assert router.resolve("/orders/1") == "orders"
    assert router.resolve("/ordersx") is None


def test_router_rejects_relative_prefix() -> None:
    with pytest.raises(ValueError):
        Router().add_route("users", "users")


def test_gateway_forwards_and_adds_request_id() -> None:
    response = make_gateway().handle(Request("GET", "/users/7"))
    assert response.status == 200
    assert response.body == "users /users/7 req-1"
    assert response.headers[REQUEST_ID_HEADER] == "req-1"


def test_request_ids_are_unique_per_request() -> None:
    gateway = make_gateway()
    ids = [gateway.handle(Request("GET", "/")).headers[REQUEST_ID_HEADER] for _ in range(3)]
    assert ids == ["req-1", "req-2", "req-3"]


def test_incoming_request_id_is_preserved_case_insensitively() -> None:
    response = make_gateway().handle(Request("GET", "/", headers={"x-request-id": "abc"}))
    assert response.headers[REQUEST_ID_HEADER] == "abc"
    assert response.body.endswith("abc")


def test_no_route_gives_404() -> None:
    gateway = ApiGateway(Router([("/users", "users")]))
    assert gateway.handle(Request("GET", "/nope")).status == 404


def test_route_without_handler_gives_502() -> None:
    gateway = ApiGateway(Router([("/users", "users")]))
    assert gateway.handle(Request("GET", "/users")).status == 502


def test_handler_exception_gives_502() -> None:
    gateway = ApiGateway(Router([("/", "svc")]))

    def broken(_request: Request) -> Response:
        raise RuntimeError("database down")

    gateway.register_service("svc", broken)
    response = gateway.handle(Request("GET", "/"))
    assert (response.status, response.body) == (502, "service svc unavailable")


def test_error_with_http_status_is_respected() -> None:
    gateway = ApiGateway(Router([("/", "svc")]))

    def tripped(_request: Request) -> Response:
        raise CircuitOpenError("circuit is open")

    gateway.register_service("svc", tripped)
    assert gateway.handle(Request("GET", "/")).status == 503
