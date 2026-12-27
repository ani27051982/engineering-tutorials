"""HTTP front end for :class:`~autoscaler.live.LiveService`: send load, read the autoscaler's state.

Routes (JSON in and out, except ``/metrics``):

* ``POST /work``      body ``{"io_ms"?, "hash_rounds"?}``: one real request, served by the fleet.
  200 with the instance that served it; 503 when it was shed (queue full),
  timed out (no free slot within the deadline) or lost (its instance was
  terminated under it), with ``"error"`` saying which.
* ``POST /load``      body ``{"requests", "concurrency", "io_ms"?, "hash_rounds"?}``: the server
  sends that burst to itself in the background (202); progress is in ``/state``.
  429 while two bursts are running.
* ``GET /state``      desired, generation, instances by state, queue depth, peak ready,
  config, faults, the last decision and the background loads.
* ``GET /decisions?limit=N``  the controller's last N decisions (default 50).
* ``PUT /config``     body ``{"generation", "min"?, "max"?, "target"?}``: compare-and-set on the
  config generation; 409 if someone changed it since you read it.
* ``POST /faults``    body ``{"metrics_outage"?, "bad_deploy"?}``: break the metrics pipeline
  (the controller freezes) or deploy a version that never passes readiness.
* ``GET /health`` (503 when the control loop is stalled), ``GET /metrics`` (Prometheus text format).

A request has 10 s to arrive, headers and body together, so a client that
stops sending cannot hold a thread. A body is read by its ``Content-Length``
and by nothing else: a length that is no number is a 400, and so is a
malformed header line, which can hide a length; one above 64 KB is a 413, a
chunked body a 411. After those the connection is closed, because where the
next request starts is no longer certain.

There is no sign-in, so ``make run`` listens on 127.0.0.1 only.

Every response carries ``X-Request-ID`` (the caller's if it is short and
plain, otherwise a new ``req-000001``) and every request writes one JSON log
line with it; controller decisions log as ``ctl-<n>``.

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
from dataclasses import dataclass, field
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any
from urllib.parse import parse_qs, urlsplit

from autoscaler.live import ConfigConflict, LiveConfig, LiveService, Rejected, TooManyLoads
from autoscaler.metrics import log_event

#: Port used by ``make run`` and ``make run-all`` (assigned to this lesson).
DEFAULT_PORT = 18134

LOGGER = logging.getLogger("autoscaler.http")

_REQUEST_ID = re.compile(r"^[A-Za-z0-9._-]{1,64}$")
_LENGTH = re.compile(r"[0-9]{1,15}", re.ASCII)

MAX_IO_MS = 5_000
MAX_HASH_ROUNDS = 1_000_000
MAX_LOAD_REQUESTS = 100_000
MAX_LOAD_CONCURRENCY = 256
MIN_TARGET = 0.01                 # total / target has to stay a finite number
MAX_TARGET = 100
MAX_BODY_BYTES = 64 * 1024
REQUEST_TIMEOUT_S = 10.0          # for one request to arrive, headers and body together
MAX_DISCARD_BYTES = 1024 * 1024   # of a refused body, read away so that the answer is not lost


class BadRequest(Exception):
    """A malformed body or an argument out of range (400)."""


class Refused(Exception):
    """The body cannot be read safely: answer ``status`` and close the connection."""

    def __init__(self, status: int, error: str, message: str) -> None:
        super().__init__(message)
        self.status, self.error = status, error


@dataclass
class Reply:
    status: int
    payload: Any
    headers: list[tuple[str, str]] = field(default_factory=list)


def _dump(payload: Any) -> bytes:
    return json.dumps(payload, sort_keys=True, separators=(",", ":"), default=str).encode()


def _int(body: dict, key: str, lo: int, hi: int, default: int | None = None) -> int | None:
    value = body.get(key, default)
    if value is None:
        return None
    if isinstance(value, bool) or not isinstance(value, int) or not lo <= value <= hi:
        raise BadRequest(f"{key} must be an integer from {lo} to {hi}")
    return value


def _bool(body: dict, key: str) -> bool | None:
    value = body.get(key)
    if value is not None and not isinstance(value, bool):
        raise BadRequest(f"{key} must be true or false")
    return value


class Api:
    """The routes, independent of the socket handling (so tests can call it directly too)."""

    def __init__(self, service: LiveService) -> None:
        """Serve ``service``; HTTP requests and their latency are counted in its registry."""
        self.service = service
        r = service.registry
        self.m_requests = r.counter("http_requests_total", "HTTP requests by method, route and status.",
                                    ["method", "route", "status"])
        self.m_latency = r.histogram("http_request_duration_seconds", "Server time per HTTP request.")

    def handle(self, method: str, path: str, query: dict, body: dict, request_id: str) -> tuple[str, Reply]:
        """Route one request; returns (route, reply)."""
        s = self.service
        if path == "/health" and method == "GET":
            if s.stalled():
                return "/health", Reply(503, {"status": "stalled", "message": "the control loop is not running"})
            return "/health", Reply(200, {"status": "ok"})
        if path == "/work" and method == "POST":
            io_ms = _int(body, "io_ms", 0, MAX_IO_MS)
            rounds = _int(body, "hash_rounds", 0, MAX_HASH_ROUNDS)
            try:
                result = s.submit(io_ms, rounds, request_id)
            except Rejected as err:
                return "/work", Reply(503, {"error": err.reason, "message": str(err)}, [("Retry-After", "1")])
            return "/work", Reply(200, result)
        if path == "/load" and method == "POST":
            requests = _int(body, "requests", 1, MAX_LOAD_REQUESTS)
            concurrency = _int(body, "concurrency", 1, MAX_LOAD_CONCURRENCY)
            if requests is None or concurrency is None:
                raise BadRequest("requests and concurrency are required")
            io_ms, rounds = _int(body, "io_ms", 0, MAX_IO_MS), _int(body, "hash_rounds", 0, MAX_HASH_ROUNDS)
            try:
                started = s.start_load(requests, concurrency, io_ms, rounds)
            except TooManyLoads as err:
                return "/load", Reply(429, {"error": "too_many_loads", "message": str(err)}, [("Retry-After", "1")])
            return "/load", Reply(202, started)
        if path == "/state" and method == "GET":
            return "/state", Reply(200, s.state())
        if path == "/decisions" and method == "GET":
            try:
                limit = int(query.get("limit", ["50"])[0])
            except ValueError:
                raise BadRequest("limit must be an integer") from None
            if not 1 <= limit <= 500:
                raise BadRequest("limit must be from 1 to 500")
            return "/decisions", Reply(200, {"decisions": s.decisions(limit)})
        if path == "/config" and method in ("GET", "PUT"):
            if method == "GET":
                return "/config", Reply(200, s.config_view())
            generation = _int(body, "generation", 0, 10**9)
            if generation is None:
                raise BadRequest("generation is required (read it from GET /config)")
            target = body.get("target")
            if target is not None and (isinstance(target, bool) or not isinstance(target, (int, float))
                                       or not MIN_TARGET <= target <= MAX_TARGET):
                raise BadRequest(f"target must be a number from {MIN_TARGET} to {MAX_TARGET}")
            try:
                view = s.update_config(generation, _int(body, "min", 0, 100), _int(body, "max", 1, 100), target)
            except ValueError as err:
                raise BadRequest(str(err)) from None
            except ConfigConflict as err:
                return "/config", Reply(409, {"error": "conflict", "message": str(err), "config": s.config_view()})
            return "/config", Reply(200, view)
        if path == "/faults" and method in ("GET", "POST"):
            if method == "GET":
                return "/faults", Reply(200, s.faults())
            return "/faults", Reply(200, s.set_faults(_bool(body, "metrics_outage"), _bool(body, "bad_deploy")))
        if path in ("/health", "/work", "/load", "/state", "/decisions", "/config", "/faults", "/metrics"):
            return path, Reply(405, {"error": "method not allowed"})
        return "unknown", Reply(404, {"error": "unknown route"})


class _Arrival(io.RawIOBase):
    """Reads a socket until a deadline for the whole request: one byte a second must not extend it."""

    def __init__(self, sock: socket.socket, seconds: float) -> None:
        self._sock, self._seconds = sock, seconds
        self.restart()

    def restart(self) -> None:
        """Wait that long for the first byte of the next request; its own time starts with that byte."""
        self._idle, self._until = True, time.monotonic() + self._seconds

    def readable(self) -> bool:
        return True

    def readinto(self, buffer) -> int:
        left = self._until - time.monotonic()
        if left <= 0:
            raise TimeoutError("the request did not arrive in time")
        self._sock.settimeout(left)
        try:
            size = self._sock.recv_into(buffer)
        finally:
            self._sock.settimeout(self._seconds)  # what a write of the answer may take
        if self._idle:
            self._idle, self._until = False, time.monotonic() + self._seconds
        return size


def _parse(data: bytes) -> dict:
    """The body as a JSON object (an empty body is an empty object)."""
    try:
        body = json.loads(data or b"{}")
        json.dumps(body, ensure_ascii=False).encode()  # refuses half of a surrogate pair, which is not text
    except (ValueError, RecursionError):
        raise BadRequest("body is not valid JSON") from None
    if not isinstance(body, dict):
        raise BadRequest("body must be a JSON object")
    return body


def _make_handler(api: Api, request_timeout_s: float) -> type[BaseHTTPRequestHandler]:
    ids = itertools.count(1)
    id_lock = threading.Lock()

    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"
        # Headers and body go out in two writes; with Nagle's algorithm on, the body waits for
        # the client's delayed ACK (about 40 ms on Linux) on every keep-alive request.
        disable_nagle_algorithm = True
        timeout = request_timeout_s

        def setup(self) -> None:
            super().setup()
            self.rfile.close()
            self._arrival = _Arrival(self.connection, request_timeout_s)
            self.rfile = io.BufferedReader(self._arrival)

        def handle_one_request(self) -> None:
            self._arrival.restart()
            super().handle_one_request()

        def _new_id(self) -> str:
            with id_lock:
                return f"req-{next(ids):06d}"

        def _body(self) -> bytes:
            """Read the body by its Content-Length, or refuse it."""
            if self.request_version == "HTTP/0.9":  # "GET /path" and nothing else: no headers, no body
                return b""
            if self.headers.defects or self.headers.get_payload():
                # A line without a colon, "Content-Length : 5" or a bare carriage return can end the headers early
                # for the parser: the length after it is lost, and the body would be taken for the next request.
                raise Refused(400, "bad_request", "a header line is malformed")
            if self.headers.get("Transfer-Encoding") is not None:
                raise Refused(411, "length_required", "send the body with a Content-Length, not in chunks")
            lengths = set(self.headers.get_all("Content-Length", ["0"]))
            length = lengths.pop().strip()
            if lengths or not _LENGTH.fullmatch(length):
                raise Refused(400, "bad_request", "Content-Length must be one number, 0 or more")
            if int(length) > MAX_BODY_BYTES:
                raise Refused(413, "body_too_large", f"a body may have at most {MAX_BODY_BYTES} bytes")
            try:
                data = self.rfile.read(int(length))
            except TimeoutError:
                raise Refused(408, "request_timeout",
                              f"the body did not arrive within {request_timeout_s:g} s") from None
            if len(data) < int(length):
                raise Refused(400, "bad_request", "the body ended before its Content-Length")
            return data

        def _handle(self, method: str) -> None:
            started = time.perf_counter()
            given = self.headers.get("X-Request-ID", "")
            request_id = given if _REQUEST_ID.match(given) else self._new_id()
            route = "unknown"
            content_type = "application/json"
            raw = None
            unread = False
            try:
                data = self._body()
                try:
                    split = urlsplit(self.path)
                except ValueError:
                    raise BadRequest("the request target is not a valid URL") from None
                path = "/" + split.path.strip("/")
                if method == "GET" and path == "/metrics":
                    route, content_type = "/metrics", "text/plain; version=0.0.4; charset=utf-8"
                    raw = api.service.registry.expose().encode()
                    reply = Reply(200, None)
                else:
                    route, reply = api.handle(method, path, parse_qs(split.query), _parse(data), request_id)
            except Refused as err:
                reply, unread = Reply(err.status, {"error": err.error, "message": str(err)}), True
            except BadRequest as err:
                reply = Reply(400, {"error": "bad_request", "message": str(err)})
            except Exception as err:  # noqa: BLE001 - answer and log instead of dropping the connection
                log_event(LOGGER, "handler_error", request_id, error=repr(err))
                reply = Reply(500, {"error": "internal", "message": "unexpected error; see the server log"})
            self._answer(method, route, reply, raw, content_type, request_id, started, unread)

        def _answer(self, method: str, route: str, reply: Reply, raw: bytes | None, content_type: str,
                    request_id: str, started: float, unread: bool) -> None:
            """Count, log and send one answer; ``unread`` closes the connection after it."""
            body_bytes = raw if raw is not None else _dump(reply.payload)
            duration = time.perf_counter() - started
            # Count before sending: once a client holds its response, the request is already in /metrics.
            api.m_requests.inc(method=method, route=route, status=str(reply.status))
            api.m_latency.observe(duration)
            log_event(LOGGER, "http_request", request_id, method=method, route=route, status=reply.status,
                      duration_ms=round(duration * 1000, 3))
            self.send_response(reply.status)
            self.send_header("Content-Type", content_type)
            self.send_header("Content-Length", str(len(body_bytes)))
            self.send_header("X-Request-ID", request_id)
            for name, value in reply.headers:
                self.send_header(name, value)
            if unread or self.close_connection:
                self.send_header("Connection", "close")
            self.end_headers()
            if method != "HEAD":  # an answer to HEAD has headers only
                self.wfile.write(body_bytes)
            if unread:
                self._discard()

        def _discard(self) -> None:
            """Read away (bounded) what the client still sends: closing on unread bytes would erase the answer."""
            left, until = MAX_DISCARD_BYTES, time.monotonic() + 1.0
            try:
                self.connection.shutdown(socket.SHUT_WR)
                while left > 0 and (wait := until - time.monotonic()) > 0:
                    self.connection.settimeout(wait)
                    chunk = self.connection.recv(65536)
                    if not chunk:
                        return
                    left -= len(chunk)
            except OSError:  # the client is gone, or silent for the whole second
                return

        def send_error(self, code: int, message: str | None = None, explain: str | None = None) -> None:
            """What http.server refuses by itself (a malformed request line, an unknown method), in our own shape."""
            if self.request_version == "HTTP/0.9":  # its value until the request line is parsed: no headers
                self.request_version = self.protocol_version
            error = "not_implemented" if code == 501 else "bad_request"
            self._answer("other", "unknown", Reply(int(code), {"error": error, "message": message or error}), None,
                         "application/json", self._new_id(), time.perf_counter(), unread=True)

        def do_GET(self) -> None:  # noqa: N802 - name fixed by http.server
            self._handle("GET")

        def do_POST(self) -> None:  # noqa: N802
            self._handle("POST")

        def do_PUT(self) -> None:  # noqa: N802
            self._handle("PUT")

        def do_DELETE(self) -> None:  # noqa: N802
            self._handle("DELETE")

        def do_PATCH(self) -> None:  # noqa: N802
            self._handle("PATCH")

        def do_HEAD(self) -> None:  # noqa: N802
            self._handle("HEAD")

        def do_OPTIONS(self) -> None:  # noqa: N802
            self._handle("OPTIONS")

        def log_message(self, format: str, *args: Any) -> None:  # noqa: A002
            """Silence the default access log: the structured line above replaces it."""

    return Handler


class _Server(ThreadingHTTPServer):
    daemon_threads = True
    request_queue_size = 128

    def handle_error(self, request: Any, client_address: Any) -> None:
        """Log a handler crash as one JSON line instead of a traceback."""
        log_event(LOGGER, "handler_crashed", None, error=repr(sys.exc_info()[1]))


def make_server(service: LiveService, host: str = "127.0.0.1", port: int = 0,
                request_timeout_s: float = REQUEST_TIMEOUT_S) -> ThreadingHTTPServer:
    """Create (not start) a server around ``service``; ``port=0`` picks a free port."""
    api = Api(service)
    server = _Server((host, port), _make_handler(api, request_timeout_s))
    server.api = api
    return server


def serve_in_background(server: ThreadingHTTPServer, poll_interval: float = 0.05) -> threading.Thread:
    """Run ``serve_forever`` on a daemon thread; a short poll keeps shutdown fast."""
    thread = threading.Thread(target=server.serve_forever, kwargs={"poll_interval": poll_interval}, daemon=True)
    thread.start()
    return thread


def main() -> None:  # pragma: no cover - manual demo
    logging.basicConfig(level=logging.INFO, format="%(message)s")
    service = LiveService(LiveConfig()).start()
    srv = make_server(service, port=DEFAULT_PORT)
    print(f"serving on http://127.0.0.1:{DEFAULT_PORT}: POST /work, POST /load, GET /state, GET /decisions, "
          "GET|PUT /config, GET|POST /faults, /health, /metrics  (Ctrl-C to stop)", flush=True)
    try:
        srv.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        service.stop()


if __name__ == "__main__":  # pragma: no cover
    main()
