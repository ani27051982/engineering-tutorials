"""Sidecar: cross-cutting concerns in a proxy deployed next to the application.

The application handler only knows its business. Everything every service
needs (credentials, request ids, retries, metrics) lives in a ``Sidecar``
that receives each request first, decorates it, calls the app and records
what happened. In Kubernetes the sidecar is a second container in the same
pod (Envoy, Linkerd's proxy); here it is an object wrapping a handler, which
keeps the idea and drops the networking.

Because the concerns live outside the app, they can change without touching
it: :meth:`Sidecar.reconfigure` rotates the token or turns retries off while
the very same app object keeps serving.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import itertools
import re
from collections.abc import Callable
from dataclasses import dataclass, replace

from microservices.apigateway import REQUEST_ID_HEADER, Handler, Request, Response
from microservices.correlationid import is_valid_correlation_id

AUTHORIZATION_HEADER = "Authorization"
# Space, control characters and the Unicode line and paragraph separators.
_LOG_UNSAFE = re.compile("[\x00-\x20\x7f-\x9f\u2028\u2029]")


@dataclass(frozen=True)
class SidecarConfig:
    """What the platform team controls, separately from the app.

    Attributes:
        auth_token: credential sent as ``Authorization: Bearer <token>``; ``""`` = none.
        retry_idempotent: retry a failed ``GET`` once.
    """

    auth_token: str = ""
    retry_idempotent: bool = True


@dataclass(frozen=True)
class RouteMetrics:
    """Per-route counters: requests seen and requests that ended in a 5xx."""

    route: str
    count: int
    errors: int


def _header(headers: dict[str, str], name: str) -> str | None:
    # Header names are case-insensitive; the client may send "x-request-id".
    wanted = name.lower()
    return next((v for k, v in headers.items() if k.lower() == wanted), None)


def _log_safe(text: str) -> str:
    # The caller chooses the path. Written raw, "/x\nreq-9 GET /admin -> 200"
    # would add a line to the log that no request ever made.
    return _LOG_UNSAFE.sub(lambda m: "".join(f"%{byte:02X}" for byte in m.group().encode()), text)


def _without(headers: dict[str, str], name: str) -> dict[str, str]:
    return {k: v for k, v in headers.items() if k.lower() != name.lower()}


class Sidecar:
    """A proxy that adds auth, request ids, one GET retry and metrics to an app."""

    def __init__(
        self,
        app: Handler,
        config: SidecarConfig,
        request_ids: Callable[[], str] | None = None,
    ) -> None:
        """Wrap ``app``.

        Args:
            app: the application handler; it is never modified.
            config: the initial cross-cutting configuration.
            request_ids: produces ids for requests that arrive without a valid one;
                defaults to ``req-1``, ``req-2``, ...
        """
        self._app = app
        self._config = config
        if request_ids is None:
            counter = itertools.count(1)

            def request_ids() -> str:
                return f"req-{next(counter)}"

        self._request_ids = request_ids
        self._metrics: dict[str, tuple[int, int]] = {}
        self._log: list[str] = []

    def config(self) -> SidecarConfig:
        """The configuration currently in force."""
        return self._config

    def reconfigure(self, config: SidecarConfig) -> None:
        """Replace the configuration; later requests use it, the app is untouched."""
        self._config = config

    def handle(self, request: Request) -> Response:
        """Forward ``request`` to the app with the configured concerns. Never raises."""
        # Read the config once so one request never sees half of a reconfigure.
        config = self._config
        request_id = _header(request.headers, REQUEST_ID_HEADER) or ""
        if not is_valid_correlation_id(request_id):
            request_id = self._request_ids()
        headers = {**_without(request.headers, REQUEST_ID_HEADER), REQUEST_ID_HEADER: request_id}
        if config.auth_token:
            # The platform owns the credential, so it replaces whatever the caller sent.
            headers = {**_without(headers, AUTHORIZATION_HEADER),
                       AUTHORIZATION_HEADER: f"Bearer {config.auth_token}"}
        forwarded = replace(request, headers=headers)

        # Only GET is retried: it is safe and idempotent. Retrying a POST
        # that failed after the app had already acted would do it twice.
        max_attempts = 2 if config.retry_idempotent and request.method == "GET" else 1
        attempts = 0
        while True:
            attempts += 1
            response = self._call_app(forwarded)
            if response.status < 500 or attempts >= max_attempts:
                break

        route = f"{request.method} {request.path}"
        count, errors = self._metrics.get(route, (0, 0))
        self._metrics[route] = (count + 1, errors + (1 if response.status >= 500 else 0))
        line = f"{_log_safe(request.method)} {_log_safe(request.path)} -> {response.status} attempts={attempts}"
        self._log.append(f"{request_id} {line}")
        return replace(response, headers={**_without(response.headers, REQUEST_ID_HEADER),
                                          REQUEST_ID_HEADER: request_id})

    def _call_app(self, request: Request) -> Response:
        try:
            return self._app(request)
        except Exception as error:  # noqa: BLE001 - the proxy must answer every request
            return Response(502, f"app error: {error}")

    def metrics(self) -> list[RouteMetrics]:
        """Counters per ``"<METHOD> <path>"``, sorted by route."""
        return [RouteMetrics(route, c, e) for route, (c, e) in sorted(self._metrics.items())]

    def log(self) -> list[str]:
        """One line per request: ``"<id> <METHOD> <path> -> <status> attempts=<n>"``."""
        return list(self._log)


def main() -> None:
    """Demo: the sidecar adds auth, a request id, one GET retry and metrics without touching the app.

    Run from ``designpatterns/python``::

        python3 -m microservices.sidecar.sidecar
    """
    print("== Sidecar ==")
    flaky = {"/stock": 1}  # how many more times this path fails before it works

    def app(request: Request) -> Response:
        # The app only does business logic; it trusts the headers the sidecar set.
        left = flaky.get(request.path, 0)
        if left:
            flaky[request.path] = left - 1
            return Response(503, "warming up")
        return Response(200, f"auth={request.headers.get(AUTHORIZATION_HEADER, '-')}")

    sidecar = Sidecar(app, SidecarConfig(auth_token="s3cret"))
    for request in (
        Request("GET", "/orders", headers={AUTHORIZATION_HEADER: "Bearer forged"}),
        Request("GET", "/stock"),
        Request("POST", "/stock"),
    ):
        response = sidecar.handle(request)
        print(f"{request.method} {request.path} -> {response.status} {response.body!r} "
              f"[{REQUEST_ID_HEADER}: {response.headers[REQUEST_ID_HEADER]}]")
    flaky["/stock"] = 1
    # POST is not retried: a write that failed after the app acted would happen twice.
    print(f"POST /stock while warming up -> {sidecar.handle(Request('POST', '/stock')).status} (no retry)")
    # The platform team changes the config; the app code is untouched.
    sidecar.reconfigure(SidecarConfig(auth_token="", retry_idempotent=False))
    print(f"after reconfigure (no token) GET /orders -> {sidecar.handle(Request('GET', '/orders')).body!r}")
    print("log ->")
    for line in sidecar.log():
        print(f"  {line}")
    print(f"metrics -> {[(m.route, m.count, m.errors) for m in sidecar.metrics()]}")

    def crashing(request: Request) -> Response:
        raise RuntimeError("null pointer")

    status = Sidecar(crashing, SidecarConfig()).handle(Request("POST", "/x")).status
    print(f"app that raises -> {status} (the sidecar never raises)")


if __name__ == "__main__":
    main()
