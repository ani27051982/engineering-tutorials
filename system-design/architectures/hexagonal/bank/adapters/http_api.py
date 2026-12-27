"""Driving adapter: the HTTP API in front of the use cases.

It only translates: HTTP request to command, :class:`Outcome` or
:class:`DomainError` to status code and JSON. The CLI adapter in
:mod:`bank.adapters.cli` calls exactly the same use cases.

Routes (JSON in and out, except ``/metrics``):

* ``POST /accounts`` ``{"id", "owner", "currency", "opening_balance"?}`` -> 201, 409 if the id exists
* ``GET /accounts/<id>``, ``GET /accounts/<id>/statement`` -> 200, 404
* ``POST /transfers`` with ``Idempotency-Key``, ``{"from", "to", "amount", "currency"}``:
  201 done; 402 insufficient funds (both stored and replayed with ``Idempotent-Replayed: true``);
  404 unknown account; 400 malformed or currency mismatch (not stored); 422 key reused with
  another body; 503 too much contention (``Retry-After: 1``, not stored)
* ``POST /payouts`` with ``Idempotency-Key``, ``{"account", "beneficiary", "amount", "currency"}``:
  201 paid; 402 declined (refunded) or insufficient funds; 202 pending (the payment port gave no
  definitive answer; retry with the same key, or the worker resumes it); 400, 404, 422 and 503
  as for transfers
* ``POST /admin/notifications`` (send the outbox), ``POST /admin/payouts/resume``,
  ``GET /admin/shards``, ``POST /admin/shards`` (add one shard and rebalance)
* ``GET /health``, ``GET /metrics`` (Prometheus text format 0.0.4)

Bodies are canonical JSON (sorted keys, no spaces), so a replay is byte-identical
whichever repository adapter stored it. Every response carries ``X-Request-ID``
and every request writes one JSON log line with it. Every error, also one the
standard library finds before a route runs, is ``{"error": code, "message": text}``.

What a client may send is limited: a body needs a ``Content-Length`` of at most
64 KB (413 above that, 411 for ``Transfer-Encoding``), and headers and body have
10 s each to arrive, however often a byte comes. The body is always read before the
route runs, or the connection is closed: a body left unread on a keep-alive
connection would be taken for the next request.

There is **no authentication**: whoever reaches the port can debit any account.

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
from collections.abc import Callable
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any
from urllib.parse import unquote, urlsplit

from bank.adapters.instrument import REQUEST_ID
from bank.bootstrap import App, Config, build
from bank.domain.commands import OpenAccount, RequestPayout, TransferMoney
from bank.domain.errors import (AccountExists, AccountNotFound, CurrencyMismatch, DomainError, IdempotencyKeyReused,
                                InvalidCommand, TooMuchContention)
from bank.domain.model import Outcome
from bank.metrics import log_event

#: Port used by ``make run`` and ``make run-all`` (assigned to this lesson).
DEFAULT_PORT = 18123

LOGGER = logging.getLogger("bank.http")

_REQUEST_ID = re.compile(r"^[A-Za-z0-9._-]{1,64}$")

ERROR_STATUS = {InvalidCommand: 400, CurrencyMismatch: 400, AccountNotFound: 404, AccountExists: 409,
                IdempotencyKeyReused: 422, TooMuchContention: 503}
OUTCOME_STATUS = {"completed": 201, "rejected": 402, "pending": 202}

MAX_BODY = 64 * 1024
_HEADER_NAME = re.compile(r"[!#$%&'*+.^_`|~0-9A-Za-z-]+")
REQUEST_TIMEOUT_S = 10.0

#: Route template -> allowed methods. Metric and log labels come from here, never from the path a client sent.
ROUTES: dict[str, tuple[str, ...]] = {
    "/health": ("GET",), "/metrics": ("GET",), "/accounts": ("POST",), "/accounts/{id}": ("GET",),
    "/accounts/{id}/statement": ("GET",), "/transfers": ("POST",), "/payouts": ("POST",),
    "/admin/notifications": ("POST",), "/admin/payouts/resume": ("POST",), "/admin/shards": ("GET", "POST"),
}
COMMANDS = {"/accounts": "open_account", "/transfers": "transfer", "/payouts": "payout"}


class BadRequest(Exception):
    """A request this server cannot read. The connection is closed after the answer."""

    def __init__(self, status: int, code: str, message: str) -> None:
        super().__init__(message)
        self.status, self.code, self.message = status, code, message


class _DeadlineReader(io.RawIOBase):
    """Reads a socket until a deadline. A socket timeout alone starts again with every byte, so a client that
    sends one byte now and then would hold its thread for ever."""

    def __init__(self, sock: socket.socket, timeout_s: float) -> None:
        self._sock, self._timeout_s = sock, timeout_s
        self.restart()

    def restart(self) -> None:
        """What comes next may take ``timeout_s`` from now."""
        self._deadline = time.monotonic() + self._timeout_s

    def readable(self) -> bool:
        return True

    def readinto(self, buffer: Any) -> int:
        left = self._deadline - time.monotonic()
        if left <= 0:
            raise TimeoutError("the request did not arrive in time")
        self._sock.settimeout(left)
        try:
            return self._sock.recv_into(buffer)
        finally:
            self._sock.settimeout(self._timeout_s)  # what writes use


def route_of(target: str) -> tuple[str | None, list[str]]:
    """The route template of a request target (None if there is none) and its decoded path parts."""
    try:
        path = urlsplit(target).path
    except ValueError as err:
        raise BadRequest(400, "invalid_request", f"cannot read the request target: {err}") from None
    parts = [unquote(p) for p in path.strip("/").split("/") if p]
    names = ["{id}" if i == 1 and parts[0] == "accounts" else p for i, p in enumerate(parts)]
    template = "/" + "/".join(names)
    if template not in ROUTES or any("/" in name for name in names):  # admin%2Fshards is not admin/shards
        return None, parts
    return template, parts


def canonical(payload: Any) -> bytes:
    """Sorted keys, no spaces: the same bytes for the same answer, from any adapter."""
    return json.dumps(payload, sort_keys=True, separators=(",", ":")).encode()


class Answer:
    """Status, body bytes and extra headers of one response."""

    def __init__(self, status: int, payload: Any = None, raw: bytes | None = None,
                 headers: tuple[tuple[str, str], ...] = (), outcome: Outcome | None = None) -> None:
        self.status = status
        self.body = raw if raw is not None else canonical(payload)
        self.headers = headers
        self.outcome = outcome


def outcome_answer(outcome: Outcome) -> Answer:
    """Map a use-case outcome to HTTP."""
    headers = (("Idempotent-Replayed", "true"),) if outcome.replayed else ()
    return Answer(OUTCOME_STATUS[outcome.kind], outcome.body, headers=headers, outcome=outcome)


def error_answer(err: DomainError) -> Answer:
    """Map a domain error to HTTP (anything unmapped is a 500)."""
    status = next((s for cls, s in ERROR_STATUS.items() if isinstance(err, cls)), 500)
    headers = (("Retry-After", "1"),) if status == 503 else ()
    return error(status, err.code, err.message, headers)


def error(status: int, code: str, message: str, headers: tuple[tuple[str, str], ...] = ()) -> Answer:
    """The one shape every error has."""
    return Answer(status, {"error": code, "message": message}, headers=headers)


def _int(value: Any, name: str) -> int:
    if not isinstance(value, int) or isinstance(value, bool):
        raise InvalidCommand(f"{name} must be an integer")
    return value


def _make_handler(app: App) -> type[BaseHTTPRequestHandler]:
    """Build a handler class bound to ``app`` (http.server wants a class)."""
    ids = itertools.count(1)
    id_lock = threading.Lock()
    requests = app.registry.counter("http_requests_total", "HTTP requests by method, route and status",
                                    ("method", "route", "status"))
    latency = app.registry.histogram("http_request_duration_seconds", "server time per HTTP request", ("route",))

    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"
        # Headers and body go out in two writes; with Nagle's algorithm the body would wait for the
        # client's delayed ACK (about 40 ms on Linux) on every keep-alive request.
        disable_nagle_algorithm = True
        # A client that stops in the middle of a request (or sends none on a keep-alive connection) must not
        # hold a thread for ever. This is the limit of every write; reads have a deadline (setup).
        timeout = REQUEST_TIMEOUT_S

        def setup(self) -> None:
            super().setup()
            self.rfile.close()
            self._incoming = _DeadlineReader(self.connection, self.timeout)
            self.rfile = io.BufferedReader(self._incoming)

        def handle_one_request(self) -> None:
            self._incoming.restart()
            super().handle_one_request()

        def _read_body(self) -> bytes | None:
            """The whole body, None without a Content-Length, or BadRequest. After BadRequest unread bytes
            may be left: the caller closes the connection."""
            if getattr(self.headers, "defects", ()) or getattr(self.headers, "get_payload", str)() or not all(
                    _HEADER_NAME.fullmatch(name) for name in self.headers):
                # "Content-Length : 5", a line without a colon or a bare carriage return can end the headers early
                # for the parser (what is left becomes the payload): we could miss that a body follows.
                raise BadRequest(400, "invalid_request", "malformed headers")
            if "Transfer-Encoding" in self.headers:
                raise BadRequest(411, "length_required", "send a Content-Length, not a Transfer-Encoding")
            if "Content-Length" not in self.headers:
                self.close_connection = self.close_connection or self.command == "POST"
                return None
            lengths = set(self.headers.get_all("Content-Length"))
            text = lengths.pop().strip()
            self._incoming.restart()  # waiting for this request may have used up most of the time
            if lengths or not (text.isascii() and text.isdigit()):
                raise BadRequest(400, "invalid_request", "Content-Length must be one non-negative integer")
            if len(text) > 18 or int(text) > MAX_BODY:
                self._discard(1 << 20)
                raise BadRequest(413, "body_too_large", f"a body may have at most {MAX_BODY} bytes")
            try:
                raw = self.rfile.read(int(text))
            except TimeoutError:
                raise BadRequest(408, "request_timeout", "the body did not arrive in time") from None
            if len(raw) < int(text):
                raise BadRequest(400, "invalid_request", "the body is shorter than its Content-Length")
            return raw

        def _discard(self, limit: int) -> None:
            """Read away a body we refuse, up to a limit: closing on unread bytes can cost the client our answer."""
            left = min(limit, int(self.headers["Content-Length"][:18]))
            try:
                while left > 0 and (chunk := self.rfile.read(min(left, MAX_BODY))):
                    left -= len(chunk)
            except TimeoutError:
                pass

        def _json(self, raw: bytes | None) -> dict:
            if raw is None:
                raise BadRequest(411, "length_required", "this route needs a body with a Content-Length")
            try:
                body = json.loads(raw or b"{}")
            except (ValueError, RecursionError) as err:
                raise InvalidCommand(f"body is not valid JSON: {err}") from None
            if not isinstance(body, dict):
                raise InvalidCommand("body must be a JSON object")
            return body

        def _key(self) -> str:
            key = self.headers.get("Idempotency-Key")
            if not key:
                raise InvalidCommand("the Idempotency-Key header is required")
            return key

        def _answer(self, method: str, route: str, parts: list[str], raw: bytes | None, request_id: str) -> Answer:
            """Run one route of :data:`ROUTES` that allows ``method``."""
            service = app.service
            if route == "/health":
                return Answer(200, {"status": "ok", "adapters": app.adapters})
            if route == "/metrics":
                return Answer(200, raw=app.registry.expose().encode())
            if route == "/accounts":
                b = self._json(raw)
                cmd = OpenAccount(b.get("id"), b.get("owner"), b.get("currency"),
                                  _int(b.get("opening_balance", 0), "opening_balance"), request_id)
                return outcome_answer(service.open_account(cmd))
            if route == "/accounts/{id}":
                return Answer(200, service.get_account(parts[1]))
            if route == "/accounts/{id}/statement":
                return Answer(200, {"account": parts[1], "entries": service.statement(parts[1])})
            if route == "/transfers":
                b = self._json(raw)
                cmd = TransferMoney(b.get("from"), b.get("to"), _int(b.get("amount"), "amount"), b.get("currency"),
                                    self._key(), request_id)
                return outcome_answer(service.transfer(cmd))
            if route == "/payouts":
                b = self._json(raw)
                cmd = RequestPayout(b.get("account"), b.get("beneficiary"), _int(b.get("amount"), "amount"),
                                    b.get("currency"), self._key(), request_id)
                return outcome_answer(service.payout(cmd))
            if route == "/admin/notifications":
                return Answer(200, service.dispatch_notifications())
            if route == "/admin/payouts/resume":
                return Answer(200, service.resume_payouts())
            if method == "POST":  # the last route is /admin/shards
                report = app.add_shard()
                return Answer(200, {"slots_moved": report.slots_moved, "accounts_moved": report.accounts_moved,
                                    "rows_moved": report.rows_moved,
                                    "accounts_per_shard": report.accounts_per_shard})
            return Answer(200, {"adapter": app.store.name, "accounts_per_shard": app.store.accounts_per_shard(),
                                "slots": app.store.router.slots})

        def _handle(self, method: str) -> None:
            started = time.perf_counter()
            request_id = self._request_id()
            token = REQUEST_ID.set(request_id)
            route, command, lost = None, None, 0
            try:
                raw = self._read_body()
                route, parts = route_of(self.path)
                if route is None:
                    answer = error(404, "unknown_route", "there is nothing at this path")
                elif method not in ROUTES[route]:
                    allowed = ", ".join(ROUTES[route])
                    answer = error(405, "method_not_allowed", f"{route} takes {allowed}", (("Allow", allowed),))
                else:
                    command = COMMANDS.get(route)
                    answer = self._answer(method, route, parts, raw, request_id)
            except BadRequest as err:
                self.close_connection = True
                answer = error(err.status, err.code, err.message)
            except DomainError as err:
                answer, lost = error_answer(err), getattr(err, "attempts", 0)
            except Exception as err:  # noqa: BLE001 - the client gets an answer, the log gets the reason
                log_event(LOGGER, "request_failed", request_id, error=repr(err))
                answer = error(500, "internal_error", "the request failed; the log has the reason")
            finally:
                REQUEST_ID.reset(token)
            if command is not None:
                app.record(command, answer.outcome, None if answer.outcome else json.loads(answer.body)["error"],
                           lost)
            self._send(method, route or "unknown", answer, request_id, started)

        def _request_id(self) -> str:
            headers = getattr(self, "headers", None)  # missing when the request line itself is broken
            given = headers.get("X-Request-ID", "") if headers else ""
            if _REQUEST_ID.match(given):
                return given
            with id_lock:
                return f"req-{next(ids):06d}"

        def _send(self, method: str, route: str, answer: Answer, request_id: str, started: float) -> None:
            """Count, log and write one answer."""
            duration = time.perf_counter() - started
            requests.inc(method=method, route=route, status=str(answer.status))
            latency.observe(duration, route=route)
            o, headers = answer.outcome, getattr(self, "headers", None)
            log_event(LOGGER, "http_request", request_id, method=method, route=route, status=answer.status,
                      idempotency_key=headers.get("Idempotency-Key") if headers else None,
                      replayed=bool(o and o.replayed),
                      attempts=o.attempts if o else None, duration_ms=round(duration * 1000, 3))
            self.send_response(answer.status)
            self.send_header("Content-Type", "text/plain; version=0.0.4; charset=utf-8"
                             if route == "/metrics" and answer.status == 200 else "application/json")
            self.send_header("Content-Length", str(len(answer.body)))
            self.send_header("X-Request-ID", request_id)
            if self.close_connection:
                self.send_header("Connection", "close")
            for name, value in answer.headers:
                self.send_header(name, value)
            self.end_headers()
            if self.command != "HEAD":
                self.wfile.write(answer.body)

        def send_error(self, code: int, message: str | None = None, explain: str | None = None) -> None:
            """http.server's own errors (a broken request line, a method no route has) in our shape."""
            self.close_connection = True  # a body may follow that nobody will read
            if self.request_version == "HTTP/0.9":  # no version was read; without this the answer has no status line
                self.request_version = "HTTP/1.0"
            name = HTTPStatus(code).phrase.lower().replace(" ", "_")
            self._send("other", "unknown", error(int(code), name, message or HTTPStatus(code).phrase),
                       self._request_id(), time.perf_counter())

        def do_GET(self) -> None:  # noqa: N802 - name fixed by http.server
            self._handle("GET")

        def do_POST(self) -> None:  # noqa: N802
            self._handle("POST")

        def log_message(self, format: str, *args: Any) -> None:  # noqa: A002
            """Silence the default access log: the structured line replaces it."""

    return Handler


class _Server(ThreadingHTTPServer):
    daemon_threads = True

    def handle_error(self, request: Any, client_address: Any) -> None:
        """Log a handler crash as one JSON line instead of a traceback."""
        log_event(LOGGER, "handler_crashed", None, error=repr(sys.exc_info()[1]))


def make_server(app: App, host: str = "127.0.0.1", port: int = 0) -> ThreadingHTTPServer:
    """Create (not start) a server; ``port=0`` picks a free port."""
    return _Server((host, port), _make_handler(app))


def serve_in_background(server: ThreadingHTTPServer, poll_interval: float = 0.05) -> threading.Thread:
    """Run ``serve_forever`` on a daemon thread."""
    thread = threading.Thread(target=server.serve_forever, kwargs={"poll_interval": poll_interval}, daemon=True)
    thread.start()
    return thread


def start_workers(app: App, stop: threading.Event, notify_every_s: float = 0.2,
                  resume_every_s: float = 1.0) -> list[threading.Thread]:
    """Background loops of ``make run``: send the outbox, resume payouts stuck as pending.

    One thread each: while the payment switch hangs, a resume may wait for one timeout after the other, and
    the notifications must not wait with it. How old a pending payout must be is the core's rule, not ours.
    """

    def drain_outbox() -> None:
        while app.service.dispatch_notifications(limit=100)["sent"] == 100 and not stop.is_set():
            pass  # a full batch: there may be more, and waiting would cap the rate at 100 per wait

    def loop(every_s: float, work: Callable[[], Any]) -> None:
        while not stop.wait(every_s):
            try:
                work()
            except Exception as err:  # noqa: BLE001 - a worker must survive one bad run
                log_event(LOGGER, "worker_error", None, error=repr(err))

    threads = [threading.Thread(target=loop, args=args, daemon=True)
               for args in ((notify_every_s, drain_outbox), (resume_every_s, app.service.resume_payouts))]
    for thread in threads:
        thread.start()
    return threads


def demo_app(config: Config | None = None) -> App:
    """What ``make run`` serves: config from BANK_* variables, legacy switch with 2 ms latency, demo accounts."""
    config = config or Config.from_env(defaults={"legacy_base_ms": 2.0, "legacy_tail_ms": 1.0})
    app = build(config)
    for account_id, owner, balance in (("alice", "Alice", 100_000), ("bob", "Bob", 50_000),
                                       ("carol", "Carol", 25_000)):
        try:
            app.service.open_account(OpenAccount(account_id, owner, "USD", balance))
        except AccountExists:
            pass  # a sqlite store from an earlier run already has it
    return app


if __name__ == "__main__":  # pragma: no cover - manual demo
    logging.basicConfig(level=logging.INFO, format="%(message)s")
    application = demo_app()
    srv = make_server(application, port=DEFAULT_PORT)
    start_workers(application, threading.Event())
    print(f"serving on http://127.0.0.1:{DEFAULT_PORT} ({application.config.describe()}): POST /accounts, "
          "/transfers, /payouts (Idempotency-Key); GET /accounts/<id>, /health, /metrics  (Ctrl-C to stop)",
          flush=True)
    srv.serve_forever()
