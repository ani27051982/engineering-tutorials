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
  definitive answer; retry with the same key, or the worker resumes it)
* ``POST /admin/notifications`` (send the outbox), ``POST /admin/payouts/resume``,
  ``GET /admin/shards``, ``POST /admin/shards`` (add one shard and rebalance)
* ``GET /health``, ``GET /metrics`` (Prometheus text format 0.0.4)

Bodies are canonical JSON (sorted keys, no spaces), so a replay is byte-identical
whichever repository adapter stored it. Every response carries ``X-Request-ID``
and every request writes one JSON log line with it.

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
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any
from urllib.parse import unquote, urlsplit

from bank.adapters.instrument import REQUEST_ID
from bank.bootstrap import App, Config, build
from bank.clock import run_ids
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
    return Answer(status, {"error": err.code, "message": err.message}, headers=headers)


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

        def _body(self) -> dict:
            raw = self.rfile.read(int(self.headers.get("Content-Length", "0") or 0))
            try:
                body = json.loads(raw or b"{}")
            except (ValueError, UnicodeDecodeError) as err:
                raise InvalidCommand(f"body is not valid JSON: {err}") from None
            if not isinstance(body, dict):
                raise InvalidCommand("body must be a JSON object")
            return body

        def _key(self) -> str:
            key = self.headers.get("Idempotency-Key")
            if not key:
                raise InvalidCommand("the Idempotency-Key header is required")
            return key

        def _route(self, method: str, parts: list[str], request_id: str) -> tuple[str, str | None, Answer]:
            """Return (route template, command name or None, answer)."""
            service = app.service
            if method == "GET" and parts == ["health"]:
                return "/health", None, Answer(200, {"status": "ok", "adapters": app.adapters})
            if method == "GET" and parts == ["metrics"]:
                return "/metrics", None, Answer(200, raw=app.registry.expose().encode())
            if parts == ["accounts"] and method == "POST":
                b = self._body()
                cmd = OpenAccount(b.get("id"), b.get("owner"), b.get("currency"),
                                  _int(b.get("opening_balance", 0), "opening_balance"), request_id)
                return "/accounts", "open_account", outcome_answer(service.open_account(cmd))
            if parts[:1] == ["accounts"] and len(parts) == 2 and method == "GET":
                return "/accounts/{id}", None, Answer(200, service.get_account(parts[1]))
            if parts[:1] == ["accounts"] and len(parts) == 3 and parts[2] == "statement" and method == "GET":
                return "/accounts/{id}/statement", None, Answer(200, {"account": parts[1],
                                                                      "entries": service.statement(parts[1])})
            if parts == ["transfers"] and method == "POST":
                b = self._body()
                cmd = TransferMoney(b.get("from"), b.get("to"), _int(b.get("amount"), "amount"), b.get("currency"),
                                    self._key(), request_id)
                return "/transfers", "transfer", outcome_answer(service.transfer(cmd))
            if parts == ["payouts"] and method == "POST":
                b = self._body()
                cmd = RequestPayout(b.get("account"), b.get("beneficiary"), _int(b.get("amount"), "amount"),
                                    b.get("currency"), self._key(), request_id)
                return "/payouts", "payout", outcome_answer(service.payout(cmd))
            if parts == ["admin", "notifications"] and method == "POST":
                return "/admin/notifications", None, Answer(200, service.dispatch_notifications())
            if parts == ["admin", "payouts", "resume"] and method == "POST":
                return "/admin/payouts/resume", None, Answer(200, service.resume_payouts())
            if parts == ["admin", "shards"] and method in ("GET", "POST"):
                if method == "POST":
                    report = app.add_shard()
                    return "/admin/shards", None, Answer(200, {"slots_moved": report.slots_moved,
                                                               "accounts_moved": report.accounts_moved,
                                                               "rows_moved": report.rows_moved,
                                                               "accounts_per_shard": report.accounts_per_shard})
                return "/admin/shards", None, Answer(200, {"adapter": app.store.name,
                                                           "accounts_per_shard": app.store.accounts_per_shard(),
                                                           "slots": app.store.router.slots})
            known = parts[:1] in (["accounts"], ["transfers"], ["payouts"], ["admin"])
            return ("/" + parts[0] if parts else "unknown") if known else "unknown", None, Answer(
                405 if known else 404, {"error": "method not allowed" if known else "unknown route"})

        def _handle(self, method: str) -> None:
            started = time.perf_counter()
            given = self.headers.get("X-Request-ID", "")
            if _REQUEST_ID.match(given):
                request_id = given
            else:
                with id_lock:
                    request_id = f"req-{next(ids):06d}"
            token = REQUEST_ID.set(request_id)
            parts = [unquote(p) for p in urlsplit(self.path).path.strip("/").split("/") if p]
            route, command = "/" + "/".join(parts[:1]) if parts else "unknown", None
            try:
                route, command, answer = self._route(method, parts, request_id)
            except DomainError as err:
                answer = error_answer(err)
                command = {"transfers": "transfer", "payouts": "payout", "accounts": "open_account"}.get(
                    parts[0] if parts else "") if method == "POST" else None
                if parts[:1] == ["accounts"] and len(parts) > 1:
                    route = "/accounts/{id}" + ("/statement" if len(parts) == 3 else "")
            finally:
                REQUEST_ID.reset(token)
            if command is not None:
                app.record(command, answer.outcome, None if answer.outcome else json.loads(answer.body)["error"])
            duration = time.perf_counter() - started
            requests.inc(method=method, route=route, status=str(answer.status))
            latency.observe(duration, route=route)
            o = answer.outcome
            log_event(LOGGER, "http_request", request_id, method=method, route=route, status=answer.status,
                      idempotency_key=self.headers.get("Idempotency-Key"), replayed=bool(o and o.replayed),
                      attempts=o.attempts if o else None, duration_ms=round(duration * 1000, 3))
            self.send_response(answer.status)
            self.send_header("Content-Type", "text/plain; version=0.0.4; charset=utf-8" if route == "/metrics"
                             else "application/json")
            self.send_header("Content-Length", str(len(answer.body)))
            self.send_header("X-Request-ID", request_id)
            for name, value in answer.headers:
                self.send_header(name, value)
            self.end_headers()
            self.wfile.write(answer.body)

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


def start_workers(app: App, stop: threading.Event, notify_every_s: float = 0.2, resume_every_s: float = 1.0,
                  resume_after_ms: float = 2_000) -> threading.Thread:
    """Background loop of ``make run``: send the outbox, resume payouts stuck as pending."""

    def loop() -> None:
        last_resume = 0.0
        while not stop.wait(notify_every_s):
            try:
                app.service.dispatch_notifications()
                if time.monotonic() - last_resume >= resume_every_s:
                    last_resume = time.monotonic()
                    app.service.resume_payouts(min_age_ms=resume_after_ms)
            except Exception as err:  # noqa: BLE001 - a worker must survive one bad run
                log_event(LOGGER, "worker_error", None, error=repr(err))

    thread = threading.Thread(target=loop, daemon=True)
    thread.start()
    return thread


def demo_app(config: Config | None = None) -> App:
    """What ``make run`` serves: config from BANK_* variables, legacy switch with 2 ms latency, demo accounts."""
    config = config or Config.from_env(legacy_base_ms=2.0, legacy_tail_ms=1.0)
    app = build(config, ids=run_ids())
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
