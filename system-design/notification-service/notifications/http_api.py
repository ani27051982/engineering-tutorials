"""HTTP front end for :class:`~notifications.service.NotificationService`.

Routes (JSON in and out):

* ``POST /notifications`` with body ``{"user_id", "template", "variables",
  "channels"?, "priority"?}`` and optional header ``Idempotency-Key``
  -> ``202`` the new notification, ``200`` the original one for a repeated
  key, ``409`` if the key was used for a different request
* ``GET /notifications/<id>`` -> the notification and each channel's status
* ``GET /notifications/<id>/receipts`` -> the delivery receipt per channel
* ``PUT /users/<id>`` body: profile fields -> ``200`` the profile
* ``POST /users/<id>/opt-outs`` body ``{"channel"?, "category"?}`` -> the user's opt-outs
* ``DELETE /users/<id>/opt-outs`` same body -> the user's opt-outs
* ``POST /worker/run`` -> ``{"processed": n}``: one worker tick
* ``POST /receipts`` body ``{"provider", "provider_message_id", "status",
  "event_at"?, "callback_id"?}`` -> ``{"result": "applied" | "duplicate" |
  "stale" | "parked"}``: the providers' delivery-status webhook
  (``provider`` is the channel whose provider account calls it)
* ``GET /dead-letters`` and ``POST /dead-letters/<job_id>/redrive``
* ``GET /stats`` (JSON) and ``GET /metrics`` (Prometheus text format)

``202 Accepted`` rather than ``201`` or ``200`` because accepting is all the
request does: delivery happens later, on the worker, and may still fail.

Every response carries an ``X-Request-ID`` header (the caller's own, or a new
one) and every request writes one JSON log line with that id, the route, the
status and the duration; ``POST /notifications`` also logs the notification
id, so a support ticket ("my code never came") can be followed from the
caller's request id to the notification and its receipts.

Limits: a body needs a ``Content-Length`` (``411`` for a chunked one) of at
most 1 MiB (``413``), and it has 10 seconds to arrive (``408``); a connection
that sends no complete request head for 10 seconds is closed. Every body is
read, also on routes that need none: what stays in a keep-alive connection
would be taken for the next request.

There is no authentication. Anyone who can reach the port can change users and
post receipts, so keep it behind a gateway that authenticates callers, and
check the provider's signature on ``/receipts``.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import io
import itertools
import json
import logging
import math
import re
import socket
import threading
import time
import traceback
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any
from urllib.parse import unquote, urlsplit

from notifications.dedup import IdempotencyConflict
from notifications.metrics import Registry, log_event
from notifications.preferences import UserProfile
from notifications.providers import STATE_VALUE, RoutedProvider
from notifications.receipts import dedup_key
from notifications.service import STATUSES, NotificationService

#: Port used by ``make run`` and ``make run-all`` (assigned to this lesson).
DEFAULT_PORT = 18013

LOGGER = logging.getLogger("notifications.http")

_REQUEST_ID = re.compile(r"^[A-Za-z0-9._-]{1,64}$")

#: The head of a request has this long to arrive, and so has its body; an idle connection is closed after it.
REQUEST_TIMEOUT_S = 10.0
#: Largest body the API reads.
MAX_BODY_BYTES = 1024 * 1024

#: Seconds; from 1 ms to 10 s.
HTTP_BUCKETS = (0.001, 0.0025, 0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 0.5, 1.0, 2.5, 10.0)
#: Seconds from accepted to handed to a provider (quiet hours can make it hours).
DELIVERY_BUCKETS = (0.1, 0.5, 1, 5, 30, 60, 300, 3_600, 6 * 3_600, 12 * 3_600)


def register_metrics(service: NotificationService, registry: Registry) -> dict:
    """Add the service's metrics to ``registry``; return the ones the handler updates."""
    requests = registry.counter("http_requests_total", "HTTP requests by method, route and status",
                                ("method", "route", "status"))
    duration = registry.histogram("http_request_duration_seconds", "HTTP request latency", HTTP_BUCKETS)
    delivery = registry.histogram("notification_delivery_latency_seconds",
                                  "From accepted to handed to a provider, on the service clock", DELIVERY_BUCKETS)
    sends = registry.counter("notification_sends_total", "Messages handed to a provider",
                             ("channel", "priority"))

    def observe(job, sent_at: int) -> None:
        created_at = service.get(job.message.notification_id)["created_at"]
        delivery.observe(max(0, sent_at - created_at) / 1_000)
        sends.inc(channel=job.message.channel.value, priority=job.priority.name.lower())

    service.observers.append(observe)

    def deliveries() -> dict:
        counts = service.stats()["deliveries"]
        return {(s,): counts[s] for s in STATUSES}

    registry.gauge("notification_deliveries", "Deliveries by current status", ("status",), fn=deliveries)
    registry.gauge("notification_queue_depth", "Jobs waiting in the delivery queue",
                   fn=lambda: len(service.queue))
    registry.gauge("notification_dead_letters", "Jobs parked in the dead letter queue",
                   fn=lambda: len(service.dead_letters))
    registry.counter("provider_attempts_total", "Calls made to the providers of each channel", ("channel",),
                     fn=lambda: {(c.value,): p.attempts for c, p in service.providers.items()})
    registry.counter("receipt_callbacks_total", "Provider callbacks by result", ("result",),
                     fn=lambda: {(k,): v for k, v in service.receipts.counts.items()})

    def breakers() -> dict:
        return {(name,): STATE_VALUE[state] for p in service.providers.values() if isinstance(p, RoutedProvider)
                for name, state in p.breaker_states().items()}

    registry.gauge("provider_breaker_state", "Circuit breaker per provider: 0 closed, 1 half-open, 2 open",
                   ("provider",), fn=breakers)
    return {"requests": requests, "duration": duration}


def route_of(parts: list[str]) -> str:
    """The route template of a path, so metric labels do not grow with every id."""
    if parts in (["notifications"], ["stats"], ["metrics"], ["receipts"], ["dead-letters"], ["worker", "run"]):
        return "/" + "/".join(parts)
    templates = {
        (2, "notifications", None): "/notifications/{id}",
        (3, "notifications", "receipts"): "/notifications/{id}/receipts",
        (2, "users", None): "/users/{id}",
        (3, "users", "opt-outs"): "/users/{id}/opt-outs",
        (3, "dead-letters", "redrive"): "/dead-letters/{id}/redrive",
    }
    return templates.get((len(parts), parts[0], parts[2] if len(parts) == 3 else None), "unknown")


class _Refused(Exception):
    """The request is not read any further: answer ``status`` and close the connection."""

    def __init__(self, status: HTTPStatus, message: str) -> None:
        super().__init__(message)
        self.status = status


class _RequestReader(io.RawIOBase):
    """Reads the socket until a deadline, which ``restart`` sets for the head and again for the body.

    A plain socket timeout starts again with every byte, so a client that sends one byte every few
    seconds could hold its thread for hours.
    """

    def __init__(self, sock: socket.socket, seconds: float) -> None:
        super().__init__()
        self._sock = sock
        self._seconds = seconds
        self.restart()

    def restart(self, seconds: float | None = None) -> None:
        """From now on, everything has to arrive within ``seconds`` (the usual limit by default)."""
        self._until = time.monotonic() + (self._seconds if seconds is None else seconds)

    def readable(self) -> bool:
        return True

    def readinto(self, buffer) -> int:
        left = self._until - time.monotonic()
        if left <= 0:
            raise TimeoutError("the request did not arrive in time")
        self._sock.settimeout(left)
        try:
            return self._sock.recv_into(buffer)
        finally:
            self._sock.settimeout(self._seconds)  # the limit for writing the answer


def parse_object(raw: bytes) -> dict:
    """The JSON object in ``raw`` (empty means ``{}``); ``ValueError`` for anything else."""
    try:
        body = json.loads(raw or b"{}")
        if b"\\u" in raw:
            json.dumps(body, ensure_ascii=False).encode()  # "\ud800" alone is no character: no provider could send it
    except RecursionError:
        raise ValueError("the JSON is nested too deeply") from None
    except UnicodeError:
        raise ValueError("the body is not valid Unicode text") from None
    if not isinstance(body, dict):
        raise ValueError("expected a JSON object")
    return body


def _required(body: dict, *names: str) -> None:
    for name in names:
        if not isinstance(body.get(name), str) or not body[name]:
            raise ValueError(f"{name} is required")


def _make_handler(service: NotificationService, registry: Registry, handles: dict) -> type[BaseHTTPRequestHandler]:
    """Build a handler class bound to ``service`` (http.server wants a class)."""
    ids = itertools.count(1)
    id_lock = threading.Lock()

    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"
        # Without this, Nagle's algorithm delays small keep-alive responses by about 40 ms.
        disable_nagle_algorithm = True
        timeout = REQUEST_TIMEOUT_S

        def setup(self) -> None:
            super().setup()
            self.rfile.close()
            self._reader = _RequestReader(self.connection, self.timeout)
            self.rfile = io.BufferedReader(self._reader)
            self._unread = False

        def finish(self) -> None:
            if self._unread:
                self._discard_rest()
            super().finish()

        def _discard_rest(self) -> None:
            """Throw away what still comes after a refusal, for a moment and up to a limit.

            Closing a socket with unread bytes resets it, which can destroy the answer on its way.
            """
            self._reader.restart(1.0)
            try:
                self.connection.shutdown(socket.SHUT_WR)
                for _ in range(64):
                    if not self.rfile.read1(65_536):
                        break
            except OSError:
                pass  # the client is gone, or keeps sending: just close

        def handle_one_request(self) -> None:
            self._reader.restart()
            super().handle_one_request()

        def _new_request_id(self, given: str = "") -> str:
            if _REQUEST_ID.match(given):
                return given
            with id_lock:
                return f"req-{next(ids):06d}"

        def _send(self, status: HTTPStatus, body: Any, content_type: str = "application/json") -> None:
            payload = body.encode() if isinstance(body, str) else json.dumps(body, sort_keys=True).encode()
            self._status = int(status)
            self.send_response(status)
            self.send_header("Content-Type", content_type)
            self.send_header("Content-Length", str(len(payload)))
            self.send_header("X-Request-ID", self._request_id)
            if self.close_connection:
                self.send_header("Connection", "close")
            try:
                self.end_headers()
                if self.command != "HEAD":
                    self.wfile.write(payload)
            except OSError:  # the client went away: nobody is left to answer
                self.close_connection = True

        def _error(self, status: HTTPStatus, message: str) -> None:
            self._send(status, {"error": message, "request_id": self._request_id})

        def _refuse(self, status: HTTPStatus, message: str) -> None:
            """Answer and close although the rest of the request was not read."""
            self.close_connection = self._unread = True
            self._error(status, message)

        def _read_body(self) -> bytes:
            if self.request_version == "HTTP/0.9":
                return b""  # "GET /stats" and nothing else: no headers, no body
            if self.headers.defects or self.headers.get_payload() or any(name != name.strip() for name in self.headers):
                # "Content-Length : 5", a line without a colon or a bare carriage return can end the headers early
                # for the parser (what is left becomes the payload): we could miss the length of the body.
                raise _Refused(HTTPStatus.BAD_REQUEST, "malformed headers")
            if self.headers.get("Transfer-Encoding") is not None:
                raise _Refused(HTTPStatus.LENGTH_REQUIRED, "send the body with a Content-Length, not chunked")
            lengths = self.headers.get_all("Content-Length") or ["0"]
            if len(lengths) != 1 or not re.fullmatch(r"[0-9]+", lengths[0].strip()):
                raise _Refused(HTTPStatus.BAD_REQUEST, "invalid Content-Length")
            digits = lengths[0].strip().lstrip("0") or "0"
            if len(digits) > 12 or int(digits) > MAX_BODY_BYTES:
                raise _Refused(HTTPStatus.REQUEST_ENTITY_TOO_LARGE, f"the body may have {MAX_BODY_BYTES} bytes at most")
            self._reader.restart()  # an idle connection may have used up most of the time before this request
            try:
                raw = self.rfile.read(int(digits))
            except TimeoutError:
                raise _Refused(HTTPStatus.REQUEST_TIMEOUT, "the request did not arrive in time") from None
            except OSError:
                raw = b""  # the connection broke
            if len(raw) != int(digits):
                raise _Refused(HTTPStatus.BAD_REQUEST, "the body is shorter than its Content-Length")
            return raw

        def _body(self) -> dict:
            return parse_object(self._raw)

        def _route(self, method: str) -> None:
            # Per-request state lives on this handler instance (one per connection, used by one
            # thread at a time), never on the server or a shared context.
            started = time.perf_counter()
            self._request_id = self._new_request_id(self.headers.get("X-Request-ID", ""))
            self._status = 500
            self._extra: dict = {}
            try:
                parts = [unquote(p) for p in urlsplit(self.path).path.strip("/").split("/")]
            except ValueError:  # "http://[" and the like
                parts = None
            route = route_of(parts or [""])
            try:
                self._raw = self._read_body()  # always, or the rest would be read as the next request
                if parts is None:
                    raise ValueError("invalid request target")
                self._dispatch(method, parts)
            except _Refused as err:
                self._refuse(err.status, str(err))
            except IdempotencyConflict as err:
                self._error(HTTPStatus.CONFLICT, str(err))
            except KeyError as err:
                self._error(HTTPStatus.NOT_FOUND, f"not found: {err.args[0]}")
            except (ValueError, TypeError, RecursionError, OverflowError) as err:  # TemplateError is a ValueError
                self._error(HTTPStatus.BAD_REQUEST, str(err))
            except Exception:  # noqa: BLE001 - the client gets an answer and the log gets the reason
                self._extra = {"traceback": traceback.format_exc()}
                self._error(HTTPStatus.INTERNAL_SERVER_ERROR, "internal error")
            finally:
                elapsed = time.perf_counter() - started
                handles["requests"].inc(method=method, route=route, status=str(self._status))
                handles["duration"].observe(elapsed)
                log_event(LOGGER, "http_request", self._request_id, method=method, route=route,
                          status=self._status, duration_ms=round(elapsed * 1_000, 3), **self._extra)

        def _dispatch(self, method: str, parts: list[str]) -> None:
            if method == "POST" and parts == ["notifications"]:
                body = self._body()
                _required(body, "user_id", "template")
                result = service.send(
                    body["user_id"], body["template"], body.get("variables"),
                    body.get("channels"), body.get("priority", "normal"),
                    self.headers.get("Idempotency-Key"),
                )
                self._extra = {"notification_id": result["notification_id"], "duplicate": result["duplicate"]}
                self._send(HTTPStatus.OK if result["duplicate"] else HTTPStatus.ACCEPTED, result)
            elif method == "GET" and len(parts) == 2 and parts[0] == "notifications":
                self._send(HTTPStatus.OK, service.get(parts[1]))
            elif method == "GET" and len(parts) == 3 and parts[0] == "notifications" and parts[2] == "receipts":
                record = service.get(parts[1])
                out = {}
                for channel in record["deliveries"]:
                    rec = service.receipts.get(dedup_key(parts[1], channel))
                    out[channel] = rec.as_dict() if rec else None
                self._send(HTTPStatus.OK, {"notification_id": parts[1], "receipts": out})
            elif method == "PUT" and len(parts) == 2 and parts[0] == "users":
                profile = UserProfile(user_id=parts[1], **self._body())
                service.preferences.set_profile(profile)
                self._send(HTTPStatus.OK, profile.as_dict())
            elif method in ("POST", "DELETE") and len(parts) == 3 and parts[0] == "users" \
                    and parts[2] == "opt-outs":
                body = self._body()
                service.preferences.profile(parts[1])  # 404 for unknown users
                if method == "POST":
                    service.preferences.opt_out(parts[1], body.get("channel"), body.get("category"))
                else:
                    service.preferences.opt_in(parts[1], body.get("channel"), body.get("category"))
                self._send(HTTPStatus.OK, {"opt_outs": service.preferences.opt_outs(parts[1])})
            elif method == "POST" and parts == ["worker", "run"]:
                self._send(HTTPStatus.OK, {"processed": service.process_due()})
            elif method == "POST" and parts == ["receipts"]:
                body = self._body()
                _required(body, "provider", "provider_message_id", "status")
                event_at = float(body.get("event_at", service.clock.now_ms()))
                if not math.isfinite(event_at):  # json.loads accepts NaN and Infinity; no later event could win
                    raise ValueError("event_at must be a finite number")
                result = service.receipts.on_callback(body["provider"], body["provider_message_id"], body["status"],
                                                      event_at, body.get("callback_id"))
                self._extra = {"receipt": result, "provider_message_id": body["provider_message_id"]}
                self._send(HTTPStatus.OK, {"result": result})
            elif method == "GET" and parts == ["dead-letters"]:
                self._send(HTTPStatus.OK, {"jobs": [j.as_dict() for j in service.dead_letters.jobs()]})
            elif method == "POST" and len(parts) == 3 and parts[0] == "dead-letters" and parts[2] == "redrive":
                self._send(HTTPStatus.OK, service.redrive(parts[1]))
            elif method == "GET" and parts == ["stats"]:
                self._send(HTTPStatus.OK, service.stats())
            elif method == "GET" and parts == ["metrics"]:
                self._send(HTTPStatus.OK, registry.expose(), "text/plain; version=0.0.4; charset=utf-8")
            else:
                self._send(HTTPStatus.NOT_FOUND, {"error": "unknown route", "request_id": self._request_id})

        def do_GET(self) -> None:  # noqa: N802 - name fixed by http.server
            self._route("GET")

        def do_POST(self) -> None:  # noqa: N802
            self._route("POST")

        def do_PUT(self) -> None:  # noqa: N802
            self._route("PUT")

        def do_DELETE(self) -> None:  # noqa: N802
            self._route("DELETE")

        def send_error(self, code: int, message: str | None = None, explain: str | None = None) -> None:
            """What http.server refuses by itself (a broken request line, a method without a handler),
            answered, counted and logged like everything else instead of as an HTML page."""
            unsupported = code == HTTPStatus.NOT_IMPLEMENTED
            # After a broken request line ``self.headers`` may still hold the previous request's.
            self._request_id = self._new_request_id(self.headers.get("X-Request-ID", "") if unsupported else "")
            if self.request_version in ("", "HTTP/0.9"):  # not known: the request line was not understood
                self.request_version = "HTTP/1.1"
            self._refuse(HTTPStatus(code), message or HTTPStatus(code).phrase)
            # Method names come from the client, so they share one label.
            handles["requests"].inc(method="other", route="unknown", status=str(self._status))
            log_event(LOGGER, "http_request", self._request_id, method=self.command if unsupported else None,
                      route="unknown", status=self._status)

        def log_message(self, format: str, *args: Any) -> None:  # noqa: A002
            """Silence http.server's own access log: log_event writes the structured one."""

    return Handler


def make_server(service: NotificationService, host: str = "127.0.0.1", port: int = 0,
                registry: Registry | None = None) -> ThreadingHTTPServer:
    """Create (not start) a server; ``port=0`` picks a free port. ``server.registry`` holds the metrics."""
    registry = registry if registry is not None else Registry()
    handles = register_metrics(service, registry)
    server = ThreadingHTTPServer((host, port), _make_handler(service, registry, handles))
    server.daemon_threads = True
    server.registry = registry
    return server


def serve_in_background(server: ThreadingHTTPServer, poll_interval: float = 0.05) -> threading.Thread:
    """Run ``serve_forever`` on a daemon thread; a short poll keeps shutdown fast."""
    thread = threading.Thread(target=server.serve_forever, kwargs={"poll_interval": poll_interval}, daemon=True)
    thread.start()
    return thread


if __name__ == "__main__":  # pragma: no cover - manual demo
    from notifications.templates import sample_registry

    logging.basicConfig(level=logging.INFO, format="%(message)s")
    demo = NotificationService(templates=sample_registry())
    demo.preferences.set_profile(UserProfile("ana", email="ana@example.com", phone="+15550100", push_token="tok-ana"))
    srv = make_server(demo, port=DEFAULT_PORT)
    print(f"serving on http://127.0.0.1:{DEFAULT_PORT} (POST /notifications, POST /worker/run, GET /stats, "
          "GET /metrics)  (Ctrl-C to stop)", flush=True)
    srv.serve_forever()
