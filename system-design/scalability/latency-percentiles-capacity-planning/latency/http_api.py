"""HTTP front end for :class:`~latency.service.LatencyService`.

Routes (JSON in and out, except ``/metrics``):

* ``POST /samples``: body ``{"series", "host", "latencies_ms": [...], "batch_id"?,
  "timestamp_ms"?, "expected_interval_ms"?}`` -> 200 what was recorded
  (``accepted``, ``late``, ``clamped``, ``corrected_added``, ``shard``), 200 with
  ``status: duplicate`` for a retried batch (counted once), 409 batch id
  reused with other content, 400 invalid, 413 too many samples (sent, or
  added by ``expected_interval_ms``) or body over 1 MB, 422 timestamp in the
  future, 429 series or host limit reached.
* ``GET /percentiles?series=<s>&q=50,95,99,99.9&window_s=60&host=a,b&per_host=1``
  -> 200 percentiles in ms from the merged histogram (``window_s`` omitted =
  since start, otherwise 1 to 600), 404 unknown series, 400 bad parameters.
* ``GET /slo?series=<s>&threshold_ms=300&objective=0.99&window_s=600`` -> 200 the
  latency SLI (good / total) and burn rate. Both answer ``null`` instead of
  a number when there was no sample.
* ``GET /series``, ``GET /shards`` -> 200 lists; ``POST /rebalance?target=0.7``
  -> 200 the moves made.
* ``POST /plan`` body: any fields of :class:`latency.capacity.Forecast` -> 200
  the capacity plan; ``GET /queueing?arrival_per_s=&service_ms=&servers=``
  -> 200 the M/M/c prediction.
* ``GET /health`` -> ``{"status": "ok"}``; ``GET /metrics`` -> Prometheus text (0.0.4).

Every response carries an ``X-Request-ID`` (the caller's if short and plain,
otherwise a new ``req-000001``) and every request writes one JSON log line
with it, the route and the status. That includes what ``http.server`` would
answer itself with an HTML page (an unknown method, a broken request line).

What a client can do wrong ends in a clean answer: a target, header line or
body that cannot be parsed is 400, ``Transfer-Encoding`` is 411 (bodies need a
``Content-Length``), and an unexpected exception is a logged 500. A request has
10 s to arrive, headers and body together, so a client that sends a byte now
and then cannot hold a thread; a body that is late is 408. Whenever a body was
not read, the connection is closed, so its bytes are never taken for the next
request.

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
from urllib.parse import parse_qs, urlsplit

from latency.clock import SystemClock
from latency.metrics import log_event
from latency.service import Config, LatencyService

#: Port used by ``make run`` and ``make run-all`` (assigned to this lesson).
DEFAULT_PORT = 18137

#: Largest request body accepted.
MAX_BODY = 1_000_000

LOGGER = logging.getLogger("latency.http")

#: Seconds for one request to arrive, headers and body together (and for an idle connection to send the next one).
REQUEST_TIMEOUT_S = 10

#: Of a refused body, read away before the connection is closed, so that the answer is not lost.
MAX_DISCARD = 4 * MAX_BODY
DISCARD_S = 1.0

_ROUTES = frozenset({"/health", "/metrics", "/samples", "/percentiles", "/slo", "/series", "/shards", "/rebalance",
                     "/plan", "/queueing"})
_METHODS = frozenset({"GET", "POST", "PUT", "DELETE", "PATCH", "OPTIONS", "HEAD"})
_REQUEST_ID = re.compile(r"[A-Za-z0-9._-]{1,64}")
_INGEST_STATUS = {"ok": 200, "duplicate": 200, "conflict": 409, "invalid": 400, "too_large": 413, "future": 422,
                  "series_limit": 429, "host_limit": 429}


def _dump(payload: Any) -> bytes:
    def clean(o):
        if isinstance(o, float) and not math.isfinite(o):
            return None
        if isinstance(o, dict):
            return {str(k): clean(v) for k, v in o.items()}
        if isinstance(o, (list, tuple)):
            return [clean(v) for v in o]
        return o

    return json.dumps(clean(payload), sort_keys=True, separators=(",", ":")).encode()


class BadRequest(Exception):
    """A parameter could not be parsed (answered 400)."""


class BadFraming(Exception):
    """The body's length is missing, wrong or too large: the body stays unread, so the connection must close."""

    def __init__(self, status: int, message: str) -> None:
        """``status`` is the HTTP status to answer."""
        super().__init__(message)
        self.status = status


class _Arrival(io.RawIOBase):
    """Reads a socket until a deadline for the whole request: one byte a second must not extend it."""

    def __init__(self, sock: socket.socket, seconds: float) -> None:
        """Give each request ``seconds``; :meth:`restart` starts the next one."""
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


def _one(query: dict, name: str, default: str | None = None) -> str | None:
    values = query.get(name)
    return values[0] if values else default


def _number(query: dict, name: str, default: float | None = None, lo: float | None = None,
            hi: float | None = None) -> float | None:
    raw = _one(query, name)
    if raw is None:
        return default
    try:
        v = float(raw)
    except ValueError:
        raise BadRequest(f"{name} must be a number") from None
    if not math.isfinite(v) or (lo is not None and v < lo) or (hi is not None and v > hi):
        raise BadRequest(f"{name} out of range")
    return v


def _quantiles(query: dict) -> tuple[float, ...]:
    raw = _one(query, "q", "50,95,99,99.9")
    try:
        qs = tuple(float(x) / 100 for x in raw.split(",") if x)
    except ValueError:
        raise BadRequest("q must be percentages such as 50,99,99.9") from None
    if not qs or len(qs) > 20 or any(not 0 <= q <= 1 for q in qs):
        raise BadRequest("q must be 1 to 20 percentages between 0 and 100")
    return qs


def _make_handler(service: LatencyService) -> type[BaseHTTPRequestHandler]:
    """Build a handler class bound to ``service`` (http.server wants a class)."""
    ids = itertools.count(1)
    id_lock = threading.Lock()

    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"
        # Headers and body go out in two writes; with Nagle's algorithm on, the
        # body then waits for the client's delayed ACK (about 40 ms on Linux)
        # on every keep-alive request. TCP_NODELAY removes that stall.
        disable_nagle_algorithm = True
        # Without a timeout, a client that sends half a request keeps its thread and socket for ever.
        timeout = REQUEST_TIMEOUT_S

        def setup(self) -> None:
            super().setup()
            self.rfile.close()
            self._arrival = _Arrival(self.connection, self.timeout)
            self.rfile = io.BufferedReader(self._arrival)

        def handle_one_request(self) -> None:
            """One request; the headers and path of the previous one on this connection must not leak into it."""
            self.headers, self.path = {}, ""
            self._arrival.restart()
            super().handle_one_request()

        def _request_id(self) -> str:
            given = self.headers.get("X-Request-ID", "")
            if _REQUEST_ID.fullmatch(given):
                return given
            with id_lock:
                return f"req-{next(ids):06d}"

        def _send(self, status: int, body: bytes, route: str, started: float, request_id: str,
                  extra: dict) -> None:
            # Count before sending: once a client holds its response, the request is already in /metrics.
            duration = time.perf_counter() - started
            # Both labels come from fixed sets: a label a client can choose would be a new series per request.
            method = self.command if self.command in _METHODS else "other"
            service.m_requests.inc(method=method, route=route, status=str(status))
            service.m_http_latency.observe(duration)
            log_event(LOGGER, "http_request", request_id, method=method, route=route, path=self.path,
                      status=status, duration_ms=round(duration * 1000, 3), **extra)
            self.send_response(status)
            self.send_header("Content-Type", "text/plain; version=0.0.4; charset=utf-8"
                             if route == "/metrics" and status == 200 else "application/json")
            self.send_header("Content-Length", str(len(body)))
            self.send_header("X-Request-ID", request_id)
            if self.close_connection:
                self.send_header("Connection", "close")
            self.end_headers()
            if self.command != "HEAD":
                self.wfile.write(body)

        def _discard(self) -> None:
            """Read away (bounded) what the client still sends: closing on unread bytes would erase the answer."""
            left, until = MAX_DISCARD, time.monotonic() + DISCARD_S
            try:
                self.connection.shutdown(socket.SHUT_WR)
                while left > 0 and (wait := until - time.monotonic()) > 0:
                    self.connection.settimeout(wait)
                    chunk = self.connection.recv(65_536)
                    if not chunk:
                        return
                    left -= len(chunk)
            except OSError:  # the client is gone, or silent all that time
                return

        def send_error(self, code: int, message: str | None = None, explain: str | None = None) -> None:
            """Replace the HTML page of ``http.server`` (unknown method, broken request line, huge header)."""
            self.close_connection = True  # what follows on this connection was not read or not understood
            if self.request_version == "HTTP/0.9":  # nothing parsed yet (Python 3.12): 0.9 has no status line, send one
                self.request_version = "HTTP/1.0"
            self._send(int(code), _dump({"error": HTTPStatus(code).phrase.lower()}), "unknown", time.perf_counter(),
                       self._request_id(), {})
            self._discard()

        def _read_body(self, path: str) -> bytes:
            """The whole body, or :class:`BadFraming` when its length cannot be trusted."""
            if self.request_version == "HTTP/0.9":  # "GET /path" and nothing else: no headers, no body
                return b""
            if self.headers.defects or self.headers.get_payload():
                # A line without a colon, "Content-Length : 5" or a bare carriage return can end the headers early
                # for the parser: the length after it is lost, and the body would be taken for the next request.
                raise BadFraming(400, "a header line is malformed")
            if self.headers.get("Transfer-Encoding") is not None:
                raise BadFraming(411, "Transfer-Encoding is not supported: send a Content-Length")
            given = {v.strip() for v in self.headers.get_all("Content-Length", [])}
            if not given:
                if self.command == "POST" and path in ("/samples", "/plan"):
                    raise BadFraming(411, "Content-Length is required")
                return b""
            text = given.pop()
            if given or not (text.isascii() and text.isdigit()):
                raise BadFraming(400, "bad Content-Length")
            if len(text) > 18 or int(text) > MAX_BODY:
                raise BadFraming(413, f"body over {MAX_BODY} bytes")
            length = int(text)
            try:
                raw = self.rfile.read(length)
            except TimeoutError:
                raise BadFraming(408, f"the body did not arrive within {self.timeout} s") from None
            except ConnectionError:  # the client went away: not our failure, so not a 500
                raise BadFraming(400, "the connection was lost while the body was read") from None
            if len(raw) < length:
                raise BadFraming(400, "the body is shorter than its Content-Length")
            return raw

        def _body(self, raw: bytes) -> dict:
            try:
                data = json.loads(raw or b"{}")
            except (ValueError, RecursionError):  # RecursionError: thousands of nested brackets
                raise BadRequest("body must be JSON") from None
            if not isinstance(data, dict):
                raise BadRequest("body must be a JSON object")
            return data

        def _route(self, method: str, path: str, query: dict, raw: bytes,
                   request_id: str) -> tuple[str, int, bytes, dict]:
            """Returns ``(route, status, body, log fields)``."""
            if method == "GET" and path == "/health":
                return "/health", 200, _dump({"status": "ok"}), {}
            if method == "GET" and path == "/metrics":
                service.refresh_metrics()
                return "/metrics", 200, service.registry.expose().encode(), {}
            if method == "POST" and path == "/samples":
                data = self._body(raw)
                r = service.ingest(data.get("series"), data.get("host"), data.get("latencies_ms"),
                                   data.get("batch_id"), data.get("timestamp_ms"), data.get("expected_interval_ms"),
                                   request_id)
                fields = {"series": r.series, "batch_status": r.status, "accepted": r.accepted}
                return "/samples", _INGEST_STATUS[r.status], _dump(r.view()), fields
            if method == "GET" and path == "/percentiles":
                series = _one(query, "series")
                if not series:
                    raise BadRequest("series is required")
                window = _number(query, "window_s", None, 1, service.max_window_ms / 1000)
                hosts = [h for h in (_one(query, "host", "") or "").split(",") if h] or None
                out = service.query(series, _quantiles(query), None if window is None else window * 1000, hosts,
                                    _one(query, "per_host", "0") == "1")
                if out is None:
                    return "/percentiles", 404, _dump({"error": "unknown_series", "series": series}), {}
                return "/percentiles", 200, _dump(out), {"series": series, "count": out["count"]}
            if method == "GET" and path == "/slo":
                series = _one(query, "series")
                if not series:
                    raise BadRequest("series is required")
                threshold = _number(query, "threshold_ms", 300.0, 0, 3_600_000)
                objective = _number(query, "objective", 0.99, 0.5, 0.99999)
                window = _number(query, "window_s", None, 1, service.max_window_ms / 1000)
                out = service.slo(series, threshold, objective, None if window is None else window * 1000)
                if out is None:
                    return "/slo", 404, _dump({"error": "unknown_series", "series": series}), {}
                return "/slo", 200, _dump(out), {"series": series}
            if method == "GET" and path == "/series":
                return "/series", 200, _dump({"series": service.series_view()}), {}
            if method == "GET" and path == "/shards":
                return "/shards", 200, _dump({"shards": service.shard_view()}), {}
            if method == "POST" and path == "/rebalance":
                target = _number(query, "target", 0.7, 0.05, 1.0)
                out = service.rebalance(target, request_id)
                return "/rebalance", 200, _dump(out), {"moves": out["applied"]}
            if method == "POST" and path == "/plan":
                params = self._body(raw)
                try:
                    out = service.plan_capacity(params)
                except ValueError as e:
                    raise BadRequest(str(e)) from None
                return "/plan", 200, _dump(out), {"instances_total": out["instances_total"]}
            if method == "GET" and path == "/queueing":
                servers = _number(query, "servers", 1, 1, 100_000)
                if servers != int(servers):
                    raise BadRequest("servers must be a whole number")
                out = service.queueing(_number(query, "arrival_per_s", 0.0, 0, 1e9),
                                       _number(query, "service_ms", 10.0, 1e-6, 1e6), int(servers))
                return "/queueing", 200, _dump(out), {}
            if path in _ROUTES:
                return path, 405, _dump({"error": "method not allowed"}), {}
            return "unknown", 404, _dump({"error": "unknown route"}), {}

        def _handle(self, method: str) -> None:
            started = time.perf_counter()
            request_id = self._request_id()
            path, unread = "", False
            try:
                try:
                    url = urlsplit(self.path)
                except ValueError:  # for example "http://[": not a URL
                    self._read_body("")
                    raise BadRequest("the request target is not a valid URL") from None
                path = url.path
                raw = self._read_body(path)
                route, status, body, fields = self._route(method, path, parse_qs(url.query), raw, request_id)
            except BadRequest as e:
                route, status, body, fields = "", 400, _dump({"error": "bad_request", "message": str(e)}), {}
            except BadFraming as e:
                self.close_connection = unread = True  # unread bytes must not be taken for the next request
                route, status, body, fields = "", e.status, _dump({"error": "bad_request", "message": str(e)}), {}
            except Exception as e:  # noqa: BLE001 - the client gets an answer and the operator a log line, always
                log_event(LOGGER, "unhandled_exception", request_id, error=type(e).__name__,
                          traceback=traceback.format_exc())
                self.close_connection = True
                route, status, body, fields = "", 500, _dump({"error": "internal_error"}), {}
            if not route:
                route = path if path in _ROUTES else "unknown"
            self._send(status, body, route, started, request_id, fields)
            if unread:
                self._discard()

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

        def do_OPTIONS(self) -> None:  # noqa: N802
            self._handle("OPTIONS")

        def do_HEAD(self) -> None:  # noqa: N802
            self._handle("HEAD")

        def log_message(self, format: str, *args: Any) -> None:  # noqa: A002
            """Silence the default access log: the structured line above replaces it."""

    return Handler


def make_server(service: LatencyService, host: str = "127.0.0.1", port: int = 0) -> ThreadingHTTPServer:
    """Create (not start) a server; ``port=0`` picks a free port."""
    server = ThreadingHTTPServer((host, port), _make_handler(service))
    server.daemon_threads = True
    return server


def serve_in_background(server: ThreadingHTTPServer, poll_interval: float = 0.05) -> threading.Thread:
    """Run ``serve_forever`` on a daemon thread; a short poll keeps shutdown fast."""
    thread = threading.Thread(target=server.serve_forever, kwargs={"poll_interval": poll_interval}, daemon=True)
    thread.start()
    return thread


def demo_service() -> LatencyService:
    """What ``make run`` serves: 8 shards, 10 s slots kept for 10 minutes, 2 significant digits."""
    return LatencyService(SystemClock(), Config())


if __name__ == "__main__":  # pragma: no cover - manual demo
    logging.basicConfig(level=logging.INFO, format="%(message)s")
    srv = make_server(demo_service(), port=DEFAULT_PORT)
    print(f"serving on http://127.0.0.1:{DEFAULT_PORT}: POST /samples, GET /percentiles, GET /slo, GET /series, "
          "GET /shards, POST /rebalance, POST /plan, GET /queueing, /health, /metrics  (Ctrl-C to stop)", flush=True)
    srv.serve_forever()
