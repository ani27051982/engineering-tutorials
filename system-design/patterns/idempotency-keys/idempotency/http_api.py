"""HTTP front end for :class:`~idempotency.service.TransferService`.

Routes (JSON in and out, except ``/metrics``). The client is identified by
the ``X-Client-Id`` header (a stand-in for the API key a real service would
authenticate); keys, accounts and transfers are all scoped to it.

* ``POST /transfers`` with ``Idempotency-Key: <key>``, body
  ``{"from_account", "to", "amount", "currency", "reference"?}``:
  201 the transfer; 402 insufficient funds or declined; 404 unknown account
  (all three stored and replayed with ``Idempotent-Replayed: true``);
  409 the same key is still in progress (``Retry-After: 1``); 422 the key
  was used with a different body; 400 malformed request or missing key
  (not stored: fix it and retry with the same key); 503 the rail is
  unavailable (not stored: retry with the same key resumes the work).
* ``GET /transfers/<id>``        -> the transfer as it is now
* ``PUT /accounts/<id>``         body ``{"balance", "currency"}`` -> the account (setup)
* ``GET /accounts/<id>``         -> the account
* ``GET /health``                -> ``{"status": "ok"}``
* ``GET /metrics``               -> Prometheus text format (version 0.0.4)

A replay sends the stored body bytes exactly as they were sent the first
time; nothing is re-serialised. Every response carries an ``X-Request-ID``
(the caller's, if it is short and plain, otherwise a new ``req-000001``)
and every request writes one JSON log line with it, the route, the status,
the idempotency key and whether the answer was a replay.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import itertools
import json
import logging
import re
import sys
import threading
import time
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any
from urllib.parse import unquote, urlsplit

from idempotency.clock import SystemClock
from idempotency.fingerprint import canonical_json
from idempotency.metrics import log_event
from idempotency.service import Response, TransferService

#: Port used by ``make run`` and ``make run-all`` (assigned to this lesson).
DEFAULT_PORT = 18106

LOGGER = logging.getLogger("idempotency.http")

_REQUEST_ID = re.compile(r"^[A-Za-z0-9._-]{1,64}$")
_RESOURCES = ("transfers", "accounts")


def _json(status: int, payload: Any) -> Response:
    return Response(status, canonical_json(payload))


def _make_handler(service: TransferService, require_key: bool) -> type[BaseHTTPRequestHandler]:
    """Build a handler class bound to ``service`` (http.server wants a class)."""
    ids = itertools.count(1)
    id_lock = threading.Lock()

    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"
        # Headers and body go out in two writes; with Nagle's algorithm on, the
        # body then waits for the client's delayed ACK (about 40 ms on Linux)
        # on every keep-alive request. TCP_NODELAY removes that stall.
        disable_nagle_algorithm = True

        def _send(self, response: Response, content_type: str, route: str, started: float, request_id: str,
                  key: str | None) -> None:
            # Count before sending: once a client holds its response, the request is already in /metrics.
            duration = time.perf_counter() - started
            service.m_requests.inc(method=self.command, route=route, status=str(response.status))
            service.m_latency.observe(duration)
            log_event(LOGGER, "http_request", request_id, method=self.command, route=route, path=self.path,
                      status=response.status, idempotency_key=key, replayed=response.replayed,
                      duration_ms=round(duration * 1000, 3))
            self.send_response(response.status)
            self.send_header("Content-Type", content_type)
            self.send_header("Content-Length", str(len(response.body)))
            self.send_header("X-Request-ID", request_id)
            for name, value in response.headers:
                self.send_header(name, value)
            self.end_headers()
            self.wfile.write(response.body)

        def _body(self) -> Any:
            raw = self.rfile.read(int(self.headers.get("Content-Length", "0") or 0))
            try:
                return json.loads(raw or b"{}")
            except (ValueError, UnicodeDecodeError) as err:
                raise ValueError(f"body is not valid JSON: {err}") from None

        def _route(self, method: str, parts: list[str], request_id: str) -> tuple[str, Response]:
            if method == "GET" and parts == ["health"]:
                return "/health", _json(200, {"status": "ok"})
            if method == "GET" and parts == ["metrics"]:
                return "/metrics", Response(200, service.registry.expose().encode())
            if not parts or parts[0] not in _RESOURCES or len(parts) > 2:
                return "unknown", _json(404, {"error": "unknown route"})
            route = "/" + parts[0] + ("/{id}" if len(parts) == 2 else "")
            client = self.headers.get("X-Client-Id", "")
            if not client:
                return route, _json(401, {"error": "missing_client_id"})
            if method == "POST" and parts == ["transfers"]:
                key = self.headers.get("Idempotency-Key")
                if key is None and require_key:
                    return route, _json(400, {"error": "missing_idempotency_key"})
                return route, service.submit(client, key, self._body(), request_id)
            if method == "GET" and parts[0] == "transfers" and len(parts) == 2:
                transfer = service.get_transfer(client, parts[1])
                return route, (_json(200, transfer.view()) if transfer else _json(404, {"error": "no such transfer"}))
            if parts[0] == "accounts" and len(parts) == 2:
                if method == "PUT":
                    body = self._body()
                    balance, currency = body.get("balance"), body.get("currency", "USD")
                    if not isinstance(balance, int) or isinstance(balance, bool) or balance < 0:
                        raise ValueError("balance must be a non-negative integer")
                    account = service.put_account(client, parts[1], balance, currency)
                    return route, _json(200, {"account": account.account_id, "balance": account.balance,
                                              "currency": account.currency})
                if method == "GET":
                    account = service.get_account(client, parts[1])
                    if account is None:
                        return route, _json(404, {"error": "no such account"})
                    return route, _json(200, {"account": account.account_id, "balance": account.balance,
                                              "currency": account.currency})
            return route, _json(405, {"error": "method not allowed"})

        def _handle(self, method: str) -> None:
            started = time.perf_counter()
            given = self.headers.get("X-Request-ID", "")
            if _REQUEST_ID.match(given):
                request_id = given
            else:
                with id_lock:
                    request_id = f"req-{next(ids):06d}"
            parts = [unquote(p) for p in urlsplit(self.path).path.strip("/").split("/") if p]
            route = "unknown"
            try:
                route, response = self._route(method, parts, request_id)
            except ValueError as err:
                response = _json(400, {"error": "invalid_request", "message": str(err)})
                if parts and parts[0] in _RESOURCES:
                    route = "/" + parts[0] + ("/{id}" if len(parts) == 2 else "")
            content_type = ("text/plain; version=0.0.4; charset=utf-8" if route == "/metrics"
                            else "application/json")
            self._send(response, content_type, route, started, request_id, self.headers.get("Idempotency-Key"))

        def do_GET(self) -> None:  # noqa: N802 - name fixed by http.server
            self._handle("GET")

        def do_POST(self) -> None:  # noqa: N802
            self._handle("POST")

        def do_PUT(self) -> None:  # noqa: N802
            self._handle("PUT")

        def log_message(self, format: str, *args: Any) -> None:  # noqa: A002
            """Silence the default access log: the structured line above replaces it."""

    return Handler


class _Server(ThreadingHTTPServer):
    """A threading server that logs a handler crash as one JSON line instead of a traceback.

    A request whose process "dies" (an injected :class:`~idempotency.service.Crash`) gets no
    response: the connection is closed, which is what a client sees when a server pod dies.
    """

    daemon_threads = True

    def handle_error(self, request: Any, client_address: Any) -> None:
        """Called by socketserver when a handler raised; the connection is then closed."""
        log_event(LOGGER, "handler_crashed", None, error=repr(sys.exc_info()[1]))


def make_server(service: TransferService, host: str = "127.0.0.1", port: int = 0,
                require_key: bool = True) -> ThreadingHTTPServer:
    """Create (not start) a server; ``port=0`` picks a free port."""
    server = _Server((host, port), _make_handler(service, require_key))
    server.daemon_threads = True
    return server


def serve_in_background(server: ThreadingHTTPServer, poll_interval: float = 0.05) -> threading.Thread:
    """Run ``serve_forever`` on a daemon thread; a short poll keeps shutdown fast."""
    thread = threading.Thread(target=server.serve_forever, kwargs={"poll_interval": poll_interval}, daemon=True)
    thread.start()
    return thread


def demo_service() -> TransferService:
    """What ``make run`` serves: 4 shards, wall clock, 30 s lease, recovery worker every second."""
    service = TransferService(clock=SystemClock(), lease_ms=30_000)
    for client in ("acme", "globex"):
        service.put_account(client, "acc-1", 1_000_000, "USD")
    service.start_workers(interval_s=1.0)
    return service


if __name__ == "__main__":  # pragma: no cover - manual demo
    logging.basicConfig(level=logging.INFO, format="%(message)s")
    srv = make_server(demo_service(), port=DEFAULT_PORT)
    print(f"serving on http://127.0.0.1:{DEFAULT_PORT}: POST /transfers (X-Client-Id, Idempotency-Key), "
          "GET /transfers/<id>, PUT|GET /accounts/<id>, /health, /metrics  (Ctrl-C to stop)", flush=True)
    srv.serve_forever()
