"""HTTP front end for :class:`~autoscaler.live.LiveService`: send load, read the autoscaler's state.

Routes (JSON in and out, except ``/metrics``):

* ``POST /work``      body ``{"io_ms"?, "hash_rounds"?}``: one real request, served by the fleet.
  200 with the instance that served it; 503 when it was shed (queue full),
  timed out (no free slot within the deadline) or lost (its instance was
  terminated under it), with ``"error"`` saying which.
* ``POST /load``      body ``{"requests", "concurrency", "io_ms"?, "hash_rounds"?}``: the server
  sends that burst to itself in the background (202); progress is in ``/state``.
* ``GET /state``      desired, generation, instances by state, queue depth, peak ready,
  config, faults, the last decision and the background loads.
* ``GET /decisions?limit=N``  the controller's last N decisions (default 50).
* ``PUT /config``     body ``{"generation", "min"?, "max"?, "target"?}``: compare-and-set on the
  config generation; 409 if someone changed it since you read it.
* ``POST /faults``    body ``{"metrics_outage"?, "bad_deploy"?}``: break the metrics pipeline
  (the controller freezes) or deploy a version that never passes readiness.
* ``GET /health``, ``GET /metrics`` (Prometheus text format).

Every response carries ``X-Request-ID`` (the caller's if it is short and
plain, otherwise a new ``req-000001``) and every request writes one JSON log
line with it; controller decisions log as ``ctl-<n>``.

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
from dataclasses import dataclass, field
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any
from urllib.parse import parse_qs, urlsplit

from autoscaler.live import ConfigConflict, LiveConfig, LiveService, Rejected
from autoscaler.metrics import log_event

#: Port used by ``make run`` and ``make run-all`` (assigned to this lesson).
DEFAULT_PORT = 18134

LOGGER = logging.getLogger("autoscaler.http")

_REQUEST_ID = re.compile(r"^[A-Za-z0-9._-]{1,64}$")

MAX_IO_MS = 5_000
MAX_HASH_ROUNDS = 1_000_000
MAX_LOAD_REQUESTS = 100_000
MAX_LOAD_CONCURRENCY = 256


class BadRequest(Exception):
    """A malformed body or an argument out of range (400)."""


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
            started = s.start_load(requests, concurrency, _int(body, "io_ms", 0, MAX_IO_MS),
                                   _int(body, "hash_rounds", 0, MAX_HASH_ROUNDS))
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
                                       or not 0 < target <= 100):
                raise BadRequest("target must be a number above 0 and at most 100")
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


def _make_handler(api: Api) -> type[BaseHTTPRequestHandler]:
    ids = itertools.count(1)
    id_lock = threading.Lock()

    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"
        # Headers and body go out in two writes; with Nagle's algorithm on, the body waits for
        # the client's delayed ACK (about 40 ms on Linux) on every keep-alive request.
        disable_nagle_algorithm = True

        def _handle(self, method: str) -> None:
            started = time.perf_counter()
            given = self.headers.get("X-Request-ID", "")
            if _REQUEST_ID.match(given):
                request_id = given
            else:
                with id_lock:
                    request_id = f"req-{next(ids):06d}"
            split = urlsplit(self.path)
            path = "/" + split.path.strip("/")
            route = "unknown"
            content_type = "application/json"
            raw = None
            try:
                length = int(self.headers.get("Content-Length", "0") or 0)
                data = self.rfile.read(length) if length else b""
                if method == "GET" and path == "/metrics":
                    route, content_type = "/metrics", "text/plain; version=0.0.4; charset=utf-8"
                    raw = api.service.registry.expose().encode()
                    reply = Reply(200, None)
                else:
                    try:
                        body = json.loads(data or b"{}")
                    except (ValueError, UnicodeDecodeError):
                        raise BadRequest("body is not valid JSON") from None
                    if not isinstance(body, dict):
                        raise BadRequest("body must be a JSON object")
                    route, reply = api.handle(method, path, parse_qs(split.query), body, request_id)
            except BadRequest as err:
                reply = Reply(400, {"error": "bad_request", "message": str(err)})
            except Exception as err:  # noqa: BLE001 - answer and log instead of dropping the connection
                log_event(LOGGER, "handler_error", request_id, error=repr(err))
                reply = Reply(500, {"error": "internal", "message": "unexpected error; see the server log"})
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
            self.end_headers()
            self.wfile.write(body_bytes)

        def do_GET(self) -> None:  # noqa: N802 - name fixed by http.server
            self._handle("GET")

        def do_POST(self) -> None:  # noqa: N802
            self._handle("POST")

        def do_PUT(self) -> None:  # noqa: N802
            self._handle("PUT")

        def do_DELETE(self) -> None:  # noqa: N802
            self._handle("DELETE")

        def log_message(self, format: str, *args: Any) -> None:  # noqa: A002
            """Silence the default access log: the structured line above replaces it."""

    return Handler


class _Server(ThreadingHTTPServer):
    daemon_threads = True
    request_queue_size = 128

    def handle_error(self, request: Any, client_address: Any) -> None:
        """Log a handler crash as one JSON line instead of a traceback."""
        log_event(LOGGER, "handler_crashed", None, error=repr(sys.exc_info()[1]))


def make_server(service: LiveService, host: str = "127.0.0.1", port: int = 0) -> ThreadingHTTPServer:
    """Create (not start) a server around ``service``; ``port=0`` picks a free port."""
    api = Api(service)
    server = _Server((host, port), _make_handler(api))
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
