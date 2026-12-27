"""API Gateway: one entry point that routes requests to back-end services.

* ``Router`` holds ``(prefix, service)`` routes and picks the **longest prefix
  that matches on a path-segment boundary**: ``/users`` matches ``/users`` and
  ``/users/42`` but not ``/usersx``. The prefix ``/`` is a catch-all.
* ``ApiGateway`` resolves the route, adds an ``X-Request-Id`` header so one
  request can be traced across services, calls the service's handler, and
  turns failures into HTTP status codes (404, 502, 503).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import itertools
from collections.abc import Callable
from dataclasses import dataclass, field, replace

REQUEST_ID_HEADER = "X-Request-Id"


@dataclass(frozen=True)
class Request:
    """A minimal HTTP request as seen by the gateway and the services."""

    method: str
    path: str
    headers: dict[str, str] = field(default_factory=dict)
    body: str = ""


@dataclass(frozen=True)
class Response:
    """A minimal HTTP response."""

    status: int
    body: str = ""
    headers: dict[str, str] = field(default_factory=dict)


#: A service is just a function from request to response.
Handler = Callable[[Request], Response]


class Router:
    """Longest-prefix route table."""

    def __init__(self, routes: list[tuple[str, str]] | None = None) -> None:
        """Create a router, optionally pre-loaded with ``(prefix, service)`` pairs."""
        self._routes: list[tuple[str, str]] = []
        for prefix, service in routes or []:
            self.add_route(prefix, service)

    def add_route(self, prefix: str, service: str) -> None:
        """Route paths under ``prefix`` to ``service``.

        A trailing slash is ignored (``/users/`` is stored as ``/users``) so
        that the segment-boundary check below has one form to deal with.

        Raises:
            ValueError: if ``prefix`` does not start with ``/``.
        """
        if not prefix.startswith("/"):
            raise ValueError(f"route prefix must start with '/': {prefix!r}")
        normalized = prefix.rstrip("/") or "/"
        self._routes.append((normalized, service))

    @staticmethod
    def _matches(prefix: str, path: str) -> bool:
        # Comparing whole segments is the point: a bare startswith("/users")
        # would wrongly send "/usersx" to the user service.
        return prefix == "/" or path == prefix or path.startswith(prefix + "/")

    def resolve(self, path: str) -> str | None:
        """Return the service for ``path``, or ``None`` when no route matches.

        Ties on length cannot happen for distinct prefixes; if the same prefix
        was added twice, the first registration wins. O(number of routes).
        """
        best: str | None = None
        best_len = -1
        for prefix, service in self._routes:
            if self._matches(prefix, path) and len(prefix) > best_len:
                best, best_len = service, len(prefix)
        return best


def _find_header(headers: dict[str, str], name: str) -> str | None:
    # HTTP header names are case-insensitive ("x-request-id" == "X-Request-Id").
    wanted = name.lower()
    for key, value in headers.items():
        if key.lower() == wanted:
            return value
    return None


def _without_request_id(headers: dict[str, str]) -> dict[str, str]:
    return {k: v for k, v in headers.items() if k.lower() != REQUEST_ID_HEADER.lower()}


def _status_for(error: Exception) -> int:
    # Duck typing instead of importing every error class: any exception that
    # carries an ``http_status`` (e.g. CircuitOpenError -> 503) chooses its
    # own code; everything else is the upstream's fault -> 502 Bad Gateway.
    status = getattr(error, "http_status", 502)
    return status if isinstance(status, int) else 502


class ApiGateway:
    """Routes requests to registered service handlers."""

    def __init__(
        self,
        router: Router,
        request_ids: Callable[[], str] | None = None,
    ) -> None:
        """Create a gateway.

        Args:
            router: the route table.
            request_ids: produces a fresh id per request; defaults to
                ``req-1``, ``req-2``, ... so tests are deterministic.
        """
        self._router = router
        self._handlers: dict[str, Handler] = {}
        if request_ids is None:
            counter = itertools.count(1)

            def request_ids() -> str:
                return f"req-{next(counter)}"

        self._request_ids = request_ids

    def register_service(self, service: str, handler: Handler) -> None:
        """Attach ``handler`` to the service name used in the route table."""
        self._handlers[service] = handler

    def handle(self, request: Request) -> Response:
        """Route, forward and translate errors. Never raises.

        * no route -> 404
        * route to a service with no handler -> 502
        * handler raised -> the error's ``http_status`` or 502

        The response always carries the same ``X-Request-Id`` that the
        service saw. An id sent by the client is kept, not replaced, so a
        trace that started upstream stays one trace.
        """
        request_id = _find_header(request.headers, REQUEST_ID_HEADER) or self._request_ids()
        id_header = {REQUEST_ID_HEADER: request_id}

        service = self._router.resolve(request.path)
        if service is None:
            return Response(404, "no route", id_header)
        handler = self._handlers.get(service)
        if handler is None:
            return Response(502, f"service {service} unavailable", id_header)

        # Drop any differently-cased copy before adding ours, so the service
        # sees exactly one request-id header.
        forwarded = replace(request, headers={**_without_request_id(request.headers), **id_header})
        try:
            response = handler(forwarded)
        except Exception as error:  # noqa: BLE001 - a gateway must answer every request
            # Not str(error): it can name hosts, tables or queries. That belongs in the
            # service's own log, not in an answer to the outside.
            return Response(_status_for(error), f"service {service} unavailable", id_header)
        return replace(response, headers={**_without_request_id(response.headers), **id_header})


def main() -> None:
    """Demo: route requests by longest prefix, keep the request id, and turn failures into status codes.

    Everything runs in-process: the "services" are plain functions (see
    ``http_server.py`` for the same gateway behind a real HTTP server).

    Run from ``designpatterns/python``::

        python3 -m microservices.apigateway.gateway
    """
    print("== API Gateway ==")
    router = Router([("/users", "users"), ("/users/admin", "admin"), ("/orders", "orders"), ("/legacy", "legacy")])
    gateway = ApiGateway(router)
    gateway.register_service("users", lambda req: Response(200, f"users saw {req.path}"))
    gateway.register_service("admin", lambda req: Response(200, "admin panel"))

    def orders(req: Request) -> Response:
        raise RuntimeError("orders database unreachable")

    gateway.register_service("orders", orders)

    def show(request: Request) -> None:
        response = gateway.handle(request)
        print(f"{request.method} {request.path} -> {response.status} {response.body!r} "
              f"[{REQUEST_ID_HEADER}: {response.headers[REQUEST_ID_HEADER]}]")

    show(Request("GET", "/users/42"))
    # Longest prefix wins: /users/admin beats /users.
    show(Request("GET", "/users/admin/stats"))
    # A client-supplied request id is kept, so an upstream trace stays one trace.
    show(Request("GET", "/users", headers={"x-request-id": "client-7"}))
    # Prefixes match whole path segments: /usersx is not under /users.
    show(Request("GET", "/usersx"))
    show(Request("POST", "/orders", body="{}"))
    show(Request("GET", "/legacy/report"))
    try:
        router.add_route("users", "users")
    except ValueError as exc:
        print(f"add_route('users', ...) -> error: {exc}")


if __name__ == "__main__":
    main()
