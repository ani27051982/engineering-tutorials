"""Integration: the API gateway over real HTTP on localhost (``http.server``).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import urllib.error
import urllib.request
from collections.abc import Iterator

import pytest

from microservices.apigateway import REQUEST_ID_HEADER, ApiGateway, GatewayServer, Request, Response, Router
from microservices.circuitbreaker import CircuitOpenError

pytestmark = pytest.mark.integration

# An opener with an empty ProxyHandler: CI machines often set HTTP(S)_PROXY,
# and a request to 127.0.0.1 must never be sent to a proxy.
OPENER = urllib.request.build_opener(urllib.request.ProxyHandler({}))


def fetch(url: str, method: str = "GET", body: bytes | None = None) -> tuple[int, str, dict[str, str]]:
    request = urllib.request.Request(url, data=body, method=method)
    try:
        with OPENER.open(request, timeout=5) as response:
            return response.status, response.read().decode(), dict(response.headers.items())
    except urllib.error.HTTPError as error:  # 4xx/5xx still carry a body and headers
        return error.code, error.read().decode(), dict(error.headers.items())


@pytest.fixture
def server() -> Iterator[GatewayServer]:
    router = Router([("/users", "users"), ("/orders", "orders"), ("/down", "down")])
    gateway = ApiGateway(router)
    gateway.register_service("users", lambda r: Response(200, f"users saw {r.method} {r.path}"))
    gateway.register_service("orders", lambda r: Response(201, f"order created: {r.body}"))

    def down(_request: Request) -> Response:
        raise CircuitOpenError("circuit is open")

    gateway.register_service("down", down)
    with GatewayServer(gateway) as running:
        yield running


def test_get_is_routed_over_http(server: GatewayServer) -> None:
    status, body, headers = fetch(f"{server.base_url}/users/42?verbose=1")
    assert status == 200
    assert body == "users saw GET /users/42"
    assert headers[REQUEST_ID_HEADER] == "req-1"


def test_post_body_reaches_the_service(server: GatewayServer) -> None:
    status, body, _ = fetch(f"{server.base_url}/orders", "POST", b'{"sku": "book"}')
    assert (status, body) == (201, 'order created: {"sku": "book"}')


def test_unknown_path_is_404(server: GatewayServer) -> None:
    status, _, headers = fetch(f"{server.base_url}/nothing-here")
    assert status == 404
    assert REQUEST_ID_HEADER in headers


def test_open_circuit_is_503(server: GatewayServer) -> None:
    status, body, _ = fetch(f"{server.base_url}/down")
    assert (status, body) == (503, "service down unavailable")
