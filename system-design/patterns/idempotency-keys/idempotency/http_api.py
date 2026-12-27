"""HTTP front end for :class:`~idempotency.service.TransferService`.

Routes (JSON in and out, except ``/metrics``). The client is identified by
the ``X-Client-Id`` header (a stand-in for the API key a real service would
authenticate); keys, accounts and transfers are all scoped to it.

* ``POST /transfers`` with ``Idempotency-Key: <key>``, body
  ``{"from_account", "to", "amount", "currency", "reference"?}``:
  201 the transfer; 402 insufficient funds or declined; 404 unknown account;
  400 ``currency_mismatch`` (all four stored and replayed with
  ``Idempotent-Replayed: true``); 409 the same key is still in progress
  (``Retry-After: 1``); 422 the key was used with a different body; 400
  malformed request or missing key (not stored: fix it and retry with the
  same key); 503 the rail is unavailable (not stored: retry with the same
  key resumes the work).
* ``GET /transfers/<id>``        -> the transfer as it is now
* ``PUT /accounts/<id>``         body ``{"balance", "currency"}`` -> the account (setup)
* ``GET /accounts/<id>``         -> the account
* ``GET /health``                -> ``{"status": "ok"}``
* ``GET /metrics``               -> Prometheus text format (version 0.0.4)

A replay sends the stored body bytes exactly as they were sent the first
time; nothing is re-serialised. Every response carries an ``X-Request-ID``
(the caller's, if it is short and plain, otherwise a new ``req-000001``)
and every request writes one ``http_request`` JSON log line with it, the
route, the status, the idempotency key and whether the answer was a replay.

The body is read before anything is decided, because a keep-alive connection
must not hold unread bytes: they would be parsed as the *next* request. A
body that cannot be read safely gets an answer and ``Connection: close``:
411 without a ``Content-Length`` (chunked bodies too), 400 for a length that
is not one plain number or for malformed headers, 413 above 64 KB, 408 if the
request has not arrived within 10 s of its first byte. An unexpected exception
is logged and answered with 500.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import io
import itertools
import json
import logging
import re
import socket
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
from idempotency.service import Crash, Response, TransferService

#: Port used by ``make run`` and ``make run-all`` (assigned to this lesson).
DEFAULT_PORT = 18106

LOGGER = logging.getLogger("idempotency.http")

#: Largest request body in bytes. A transfer is about 200.
MAX_BODY = 64 * 1024

_REQUEST_ID = re.compile(r"[A-Za-z0-9._-]{1,64}")
_LENGTH = re.compile(r"[0-9]{1,18}")
_HEADER_NAME = re.compile(r"[!#$%&'*+.^_`|~0-9A-Za-z-]+")
_CURRENCY = re.compile(r"[A-Z]{3}")
_RESOURCES = ("transfers", "accounts")


def _json(status: int, payload: Any) -> Response:
    return Response(status, canonical_json(payload))


def _route_name(parts: list[str]) -> str:
    """The route template for logs and metric labels: a small fixed set, whatever paths clients ask for."""
    if parts in (["health"], ["metrics"]):
        return "/" + parts[0]
    if parts and parts[0] in _RESOURCES and len(parts) <= 2:
        return "/" + parts[0] + ("/{id}" if len(parts) == 2 else "")
    return "unknown"


class _BadRequest(Exception):
    """The client's mistake: 400. Not a plain ``ValueError``, because one that escapes from the middle of a
    transfer (a rail client that cannot parse an answer) must be a 500: the money may have moved."""


class _Unreadable(Exception):
    """The body was not read, so the connection cannot carry another request."""

    def __init__(self, status: int, error: str) -> None:
        super().__init__(error)
        self.status = status
        self.error = error


class _DeadlineReader(io.RawIOBase):
    """Reads a socket until ``deadline``. A plain socket timeout starts again with every byte, so a client
    that sends one byte every few seconds would hold its thread for ever."""

    def __init__(self, sock: socket.socket, timeout_s: float) -> None:
        self._sock = sock
        self._timeout_s = timeout_s
        self.restart()

    def restart(self) -> None:
        """Wait up to ``timeout_s`` for the first byte of a new request; from then on it has ``timeout_s`` again.
        With one deadline for both, a request after nine idle seconds would have one second left."""
        self._idle = True
        self.deadline = time.monotonic() + self._timeout_s

    def finish_within(self, seconds: float) -> None:
        """No more than ``seconds`` from now, whatever arrives."""
        self._idle = False
        self.deadline = min(self.deadline, time.monotonic() + seconds)

    def readable(self) -> bool:
        return True

    def readinto(self, buffer: Any) -> int:
        left = self.deadline - time.monotonic()
        if left <= 0:
            raise TimeoutError("the request did not arrive in time")
        self._sock.settimeout(left)
        try:
            size = self._sock.recv_into(buffer)
        finally:
            self._sock.settimeout(self._timeout_s)  # what writes use
        if self._idle:
            self._idle = False
            self.deadline = time.monotonic() + self._timeout_s
        return size


def _make_handler(service: TransferService, require_key: bool,
                  request_timeout_s: float) -> type[BaseHTTPRequestHandler]:
    """Build a handler class bound to ``service`` (http.server wants a class)."""
    ids = itertools.count(1)
    id_lock = threading.Lock()

    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"
        # Headers and body go out in two writes; with Nagle's algorithm on, the
        # body then waits for the client's delayed ACK (about 40 ms on Linux)
        # on every keep-alive request. TCP_NODELAY removes that stall.
        disable_nagle_algorithm = True
        timeout = request_timeout_s

        def setup(self) -> None:
            super().setup()
            self.rfile.close()
            self._incoming = _DeadlineReader(self.connection, request_timeout_s)
            self.rfile = io.BufferedReader(self._incoming)

        def handle_one_request(self) -> None:
            self._incoming.restart()
            self.path = None
            super().handle_one_request()

        def _send(self, response: Response, content_type: str, route: str, started: float, request_id: str,
                  key: str | None, method: str) -> None:
            # Count before sending: once a client holds its response, the request is already in /metrics.
            duration = time.perf_counter() - started
            service.m_requests.inc(method=method, route=route, status=str(response.status))
            service.m_latency.observe(duration)
            log_event(LOGGER, "http_request", request_id, method=method, route=route,
                      path=self.path, status=response.status, idempotency_key=key,
                      replayed=response.replayed, duration_ms=round(duration * 1000, 3))
            self.send_response(response.status)
            self.send_header("Content-Type", content_type)
            self.send_header("Content-Length", str(len(response.body)))
            self.send_header("X-Request-ID", request_id)
            for name, value in response.headers:
                self.send_header(name, value)
            if self.close_connection:
                self.send_header("Connection", "close")
            self.end_headers()
            if self.command != "HEAD":
                self.wfile.write(response.body)

        def _read_body(self) -> bytes:
            """The whole body, or :class:`_Unreadable`: nothing of it may stay behind on the connection."""
            if self.request_version != "HTTP/0.9" and (  # which has a path and no headers
                    self.headers.defects or self.headers.get_payload()
                    or not all(_HEADER_NAME.fullmatch(name) for name in self.headers)):
                # "Content-Length : 5", a line without a colon or a bare carriage return can end the headers early
                # for the parser (what is left becomes the payload): we could miss that a body follows.
                raise _Unreadable(400, "invalid_headers")
            if "Transfer-Encoding" in self.headers:
                raise _Unreadable(411, "length_required")
            if "Content-Length" not in self.headers:
                if self.command in ("POST", "PUT", "PATCH"):
                    raise _Unreadable(411, "length_required")
                return b""
            lengths = self.headers.get_all("Content-Length")
            if len(lengths) > 1 or not _LENGTH.fullmatch(lengths[0]):
                raise _Unreadable(400, "invalid_content_length")
            length = int(lengths[0])
            if length > MAX_BODY:
                raise _Unreadable(413, "body_too_large")
            try:
                raw = self.rfile.read(length)
            except TimeoutError:
                raise _Unreadable(408, "request_timeout") from None
            if len(raw) < length:
                raise _Unreadable(400, "incomplete_body")
            return raw

        def _discard_rest(self) -> None:
            """After an answer to an unread body: take in what the client is still sending (bounded), so
            that closing the socket does not reset the connection before the client has read the answer."""
            self._incoming.finish_within(1.0)
            try:
                self.connection.shutdown(socket.SHUT_WR)
                for _ in range(64):
                    if not self.rfile.read1(MAX_BODY):
                        break
            except OSError:  # too slow, or already gone
                pass

        def _route(self, method: str, parts: list[str], raw: bytes, request_id: str) -> Response:
            route = _route_name(parts)
            if route == "unknown":
                return _json(404, {"error": "unknown route"})
            if route == "/health" and method == "GET":
                return _json(200, {"status": "ok"})
            if route == "/metrics" and method == "GET":
                return Response(200, service.registry.expose().encode())
            if parts[0] not in _RESOURCES:
                return _json(405, {"error": "method not allowed"})
            client = self.headers.get("X-Client-Id", "")
            if not client:
                return _json(401, {"error": "missing_client_id"})
            if method == "POST" and parts == ["transfers"]:
                key = self.headers.get("Idempotency-Key")
                if key is None and require_key:
                    return _json(400, {"error": "missing_idempotency_key"})
                return service.submit(client, key, _parse(raw), request_id)
            if method == "GET" and route == "/transfers/{id}":
                transfer = service.get_transfer(client, parts[1])
                return _json(200, transfer.view()) if transfer else _json(404, {"error": "no such transfer"})
            if route == "/accounts/{id}":
                if method == "PUT":
                    return self._put_account(client, parts[1], _parse(raw))
                if method == "GET":
                    account = service.get_account(client, parts[1])
                    if account is None:
                        return _json(404, {"error": "no such account"})
                    return _json(200, {"account": account.account_id, "balance": account.balance,
                                       "currency": account.currency})
            return _json(405, {"error": "method not allowed"})

        def _put_account(self, client: str, account_id: str, body: Any) -> Response:
            if not isinstance(body, dict):
                raise _BadRequest("body must be a JSON object")
            if len(client) > 64 or len(account_id) > 64:
                raise _BadRequest("client id and account id must be at most 64 characters")
            balance, currency = body.get("balance"), body.get("currency", "USD")
            if not isinstance(balance, int) or isinstance(balance, bool) or balance < 0:
                raise _BadRequest("balance must be a non-negative integer")
            if not isinstance(currency, str) or not _CURRENCY.fullmatch(currency):
                raise _BadRequest("currency must be three capital letters")
            account = service.put_account(client, account_id, balance, currency)
            return _json(200, {"account": account.account_id, "balance": account.balance,
                               "currency": account.currency})

        def _new_request_id(self) -> str:
            with id_lock:
                return f"req-{next(ids):06d}"

        def _handle(self) -> None:
            started = time.perf_counter()
            given = self.headers.get("X-Request-ID", "")
            request_id = given if _REQUEST_ID.fullmatch(given) else self._new_request_id()
            route = "unknown"
            unread = False
            try:
                parts = _path_parts(self.path)
                route = _route_name(parts)
                response = self._route(self.command, parts, self._read_body(), request_id)
            except _Unreadable as err:
                self.close_connection = unread = True
                response = _json(err.status, {"error": err.error})
            except _BadRequest as err:
                response = _json(400, {"error": "invalid_request", "message": str(err)})
            except Crash:
                raise  # the process "died": no answer
            except Exception as err:
                # Our mistake, or a rail client that raised something else than RailUnavailable. The key keeps
                # its lease and its recovery point, so the retry or the worker finishes the request later.
                log_event(LOGGER, "handler_failed", request_id, error=repr(err))
                response = _json(500, {"error": "internal_error"})
            is_metrics = route == "/metrics" and response.status == 200
            self._send(response, "text/plain; version=0.0.4; charset=utf-8" if is_metrics else "application/json",
                       route, started, request_id, self.headers.get("Idempotency-Key"), self.command)
            if unread:
                self._discard_rest()

        def do_GET(self) -> None:  # noqa: N802 - name fixed by http.server
            self._handle()

        do_HEAD = do_POST = do_PUT = do_PATCH = do_DELETE = do_OPTIONS = do_GET  # noqa: N815

        def send_error(self, code: int, message: str | None = None, explain: str | None = None) -> None:
            """Errors http.server finds itself (a malformed request line, an unknown method), in our own shape."""
            self.close_connection = True
            self.request_version = self.protocol_version  # so that the status line and the headers are sent
            self._send(_json(int(code), {"error": "bad_request", "message": message or HTTPStatus(code).phrase}),
                       "application/json", "unknown", time.perf_counter(), self._new_request_id(), None, "other")

        def log_message(self, format: str, *args: Any) -> None:  # noqa: A002
            """Silence the default access log: the structured line above replaces it."""

    return Handler


def _path_parts(target: str) -> list[str]:
    try:
        return [unquote(p) for p in urlsplit(target).path.strip("/").split("/") if p]
    except ValueError:  # for example ``http://[/``
        raise _BadRequest("the request target is not a valid URL") from None


def _parse(raw: bytes) -> Any:
    try:
        return json.loads(raw or b"{}")
    except RecursionError:
        raise _BadRequest("body is nested too deeply") from None
    except ValueError as err:  # UnicodeDecodeError is one too
        raise _BadRequest(f"body is not valid JSON: {err}") from None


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
                require_key: bool = True, request_timeout_s: float = 10.0) -> ThreadingHTTPServer:
    """Create (not start) a server; ``port=0`` picks a free port. A request that has not arrived
    ``request_timeout_s`` after its first byte is given up, and so is a connection that is silent for as long."""
    server = _Server((host, port), _make_handler(service, require_key, request_timeout_s))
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
