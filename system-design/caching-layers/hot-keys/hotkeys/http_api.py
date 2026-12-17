"""HTTP front end for :class:`~hotkeys.service.HotKeyService`.

Routes (JSON in and out, except ``/metrics``):

* ``GET /items/<key>``  -> 200 the value, its version and where it was served
  from (``near_cache``, ``shard``, ``copy``, ``replica``, ``origin``), also in the
  ``X-Cache-Source`` and ``X-Item-Version`` headers. Optional query
  ``min_version=<n>`` (monotonic reads for a session). Optional header
  ``X-Client-Id``: reads are then rate limited per (client, key); 429 with
  ``Retry-After: 1`` when the bucket is empty. 503 with ``Retry-After: 1``
  when the cache node shed the read (overloaded).
* ``PUT /items/<key>``  -> 200 the new version and how many copies were updated.
* ``POST /like/<key>``  -> 200 one like on a sharded counter, with the aggregated count; 503 if shed.
* ``GET /likes/<key>``  -> 200 the aggregated count, its age and the number of sub-counters.
* ``GET /hot``          -> 200 the published hot keys (rate, owner shard, copies, replicas) and the
  detectors' top candidates.
* ``GET /health``       -> ``{"status": "ok"}``
* ``GET /metrics``      -> Prometheus text format (version 0.0.4)

Keys are 1 to 128 characters of letters, digits and ``. _ : -`` (``#`` is
reserved for copies and sub-counters). Every response carries an
``X-Request-ID`` (the caller's, if it is short and plain, otherwise a new
``req-000001``) and every request writes one JSON log line with it, the
route, the status, the key and the source that served it.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import itertools
import json
import logging
import re
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any
from urllib.parse import parse_qs, unquote, urlsplit

from hotkeys.clock import SystemClock
from hotkeys.metrics import log_event
from hotkeys.service import Config, HotKeyService

#: Port used by ``make run`` and ``make run-all`` (assigned to this lesson).
DEFAULT_PORT = 18115

LOGGER = logging.getLogger("hotkeys.http")

_REQUEST_ID = re.compile(r"^[A-Za-z0-9._-]{1,64}$")
_KEY = re.compile(r"^[A-Za-z0-9._:-]{1,128}$")


def _dump(payload: Any) -> bytes:
    return json.dumps(payload, sort_keys=True, separators=(",", ":")).encode()


def _make_handler(service: HotKeyService) -> type[BaseHTTPRequestHandler]:
    """Build a handler class bound to ``service`` (http.server wants a class)."""
    ids = itertools.count(1)
    id_lock = threading.Lock()

    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"
        # Headers and body go out in two writes; with Nagle's algorithm on, the
        # body then waits for the client's delayed ACK (about 40 ms on Linux)
        # on every keep-alive request. TCP_NODELAY removes that stall.
        disable_nagle_algorithm = True

        def _send(self, status: int, body: bytes, route: str, started: float, request_id: str, key: str | None,
                  source: str | None, headers: list[tuple[str, str]]) -> None:
            # Count before sending: once a client holds its response, the request is already in /metrics.
            duration = time.perf_counter() - started
            service.m_requests.inc(method=self.command, route=route, status=str(status))
            service.m_http_latency.observe(duration)
            log_event(LOGGER, "http_request", request_id, method=self.command, route=route, path=self.path,
                      status=status, key=key, source=source, duration_ms=round(duration * 1000, 3))
            self.send_response(status)
            self.send_header("Content-Type", "text/plain; version=0.0.4; charset=utf-8" if route == "/metrics"
                             else "application/json")
            self.send_header("Content-Length", str(len(body)))
            self.send_header("X-Request-ID", request_id)
            for name, value in headers:
                self.send_header(name, value)
            self.end_headers()
            self.wfile.write(body)

        def _route(self, method: str, parts: list[str], query: dict) -> tuple[str, int, bytes, str | None, list]:
            """Returns ``(route, status, body, source, extra headers)``."""
            if method == "GET" and parts == ["health"]:
                return "/health", 200, _dump({"status": "ok"}), None, []
            if method == "GET" and parts == ["metrics"]:
                service.refresh_metrics()
                return "/metrics", 200, service.registry.expose().encode(), None, []
            if method == "GET" and parts == ["hot"]:
                return "/hot", 200, _dump(service.hot_view()), None, []
            if len(parts) != 2 or parts[0] not in ("items", "like", "likes"):
                return "unknown", 404, _dump({"error": "unknown route"}), None, []
            route = f"/{parts[0]}/{{key}}"
            key = parts[1]
            if not _KEY.match(key):
                return route, 400, _dump({"error": "invalid_key",
                                          "message": "1 to 128 of letters, digits and . _ : -"}), None, []
            if parts[0] == "items" and method == "GET":
                try:
                    min_version = int(query.get("min_version", ["0"])[0])
                except ValueError:
                    return route, 400, _dump({"error": "invalid_min_version"}), None, []
                r = service.get_item(key, client=self.headers.get("X-Client-Id") or None, min_version=min_version)
                if r.status == "rate_limited":
                    return route, 429, _dump({"error": "rate_limited", "key": key}), "rate_limited", \
                        [("Retry-After", "1")]
                if r.status == "overloaded":
                    return route, 503, _dump({"error": "overloaded", "key": key, "node": r.node}), "overloaded", \
                        [("Retry-After", "1")]
                return route, 200, _dump(r.view()), r.source, [("X-Cache-Source", r.source),
                                                                ("X-Item-Version", str(r.version))]
            if parts[0] == "items" and method == "PUT":
                return route, 200, _dump(service.put_item(key).view()), None, []
            if parts[0] == "like" and method == "POST":
                status, index, _ = service.like(key)
                if status != "ok":
                    return route, 503, _dump({"error": "overloaded", "key": key}), None, [("Retry-After", "1")]
                return route, 200, _dump({"key": key, "sub_counter": index,
                                          "likes": service.likes(key)["likes"]}), None, []
            if parts[0] == "likes" and method == "GET":
                return route, 200, _dump(service.likes(key)), None, []
            return route, 405, _dump({"error": "method not allowed"}), None, []

        def _handle(self, method: str) -> None:
            started = time.perf_counter()
            given = self.headers.get("X-Request-ID", "")
            if _REQUEST_ID.match(given):
                request_id = given
            else:
                with id_lock:
                    request_id = f"req-{next(ids):06d}"
            length = int(self.headers.get("Content-Length", "0") or 0)
            if length:
                self.rfile.read(length)  # bodies are not used; read them so keep-alive stays in sync
            url = urlsplit(self.path)
            parts = [unquote(p) for p in url.path.strip("/").split("/") if p]
            route, status, body, source, headers = self._route(method, parts, parse_qs(url.query))
            key = parts[1] if len(parts) == 2 else None
            self._send(status, body, route, started, request_id, key, source, headers)

        def do_GET(self) -> None:  # noqa: N802 - name fixed by http.server
            self._handle("GET")

        def do_POST(self) -> None:  # noqa: N802
            self._handle("POST")

        def do_PUT(self) -> None:  # noqa: N802
            self._handle("PUT")

        def log_message(self, format: str, *args: Any) -> None:  # noqa: A002
            """Silence the default access log: the structured line above replaces it."""

    return Handler


def make_server(service: HotKeyService, host: str = "127.0.0.1", port: int = 0) -> ThreadingHTTPServer:
    """Create (not start) a server; ``port=0`` picks a free port."""
    server = ThreadingHTTPServer((host, port), _make_handler(service))
    server.daemon_threads = True
    return server


def serve_in_background(server: ThreadingHTTPServer, poll_interval: float = 0.05) -> threading.Thread:
    """Run ``serve_forever`` on a daemon thread; a short poll keeps shutdown fast."""
    thread = threading.Thread(target=server.serve_forever, kwargs={"poll_interval": poll_interval}, daemon=True)
    thread.start()
    return thread


def demo_service() -> HotKeyService:
    """What ``make run`` serves: 16 nodes of 1,000 ops/s, every mitigation on, 100 reads/s per (client, key)."""
    return HotKeyService(SystemClock(), Config(rate_limit_per_s=100.0, rate_limit_burst=20.0))


if __name__ == "__main__":  # pragma: no cover - manual demo
    logging.basicConfig(level=logging.INFO, format="%(message)s")
    srv = make_server(demo_service(), port=DEFAULT_PORT)
    print(f"serving on http://127.0.0.1:{DEFAULT_PORT}: GET|PUT /items/<key>, POST /like/<key>, GET /likes/<key>, "
          "GET /hot, /health, /metrics  (Ctrl-C to stop)", flush=True)
    srv.serve_forever()
