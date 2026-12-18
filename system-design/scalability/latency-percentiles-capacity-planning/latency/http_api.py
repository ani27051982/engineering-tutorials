"""HTTP front end for :class:`~latency.service.LatencyService`.

Routes (JSON in and out, except ``/metrics``):

* ``POST /samples``: body ``{"series", "host", "latencies_ms": [...], "batch_id"?,
  "timestamp_ms"?, "expected_interval_ms"?}`` -> 200 what was recorded
  (``accepted``, ``late``, ``clamped``, ``corrected_added``, ``shard``), 200 with
  ``status: duplicate`` for a retried batch (counted once), 409 batch id
  reused with other samples, 400 invalid, 413 too many samples or body over
  1 MB, 422 timestamp in the future, 429 series or host limit reached.
* ``GET /percentiles?series=<s>&q=50,95,99,99.9&window_s=60&host=a,b&per_host=1``
  -> 200 percentiles in ms from the merged histogram (``window_s`` omitted =
  since start), 404 unknown series, 400 bad parameters.
* ``GET /slo?series=<s>&threshold_ms=300&objective=0.99&window_s=600`` -> 200 the
  latency SLI (good / total) and burn rate.
* ``GET /series``, ``GET /shards`` -> 200 lists; ``POST /rebalance?target=0.7``
  -> 200 the moves made.
* ``POST /plan`` body: any fields of :class:`latency.capacity.Forecast` -> 200
  the capacity plan; ``GET /queueing?arrival_per_s=&service_ms=&servers=``
  -> 200 the M/M/c prediction.
* ``GET /health`` -> ``{"status": "ok"}``; ``GET /metrics`` -> Prometheus text (0.0.4).

Every response carries an ``X-Request-ID`` (the caller's if short and plain,
otherwise a new ``req-000001``) and every request writes one JSON log line
with it, the route and the status.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import itertools
import json
import logging
import math
import re
import threading
import time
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

_REQUEST_ID = re.compile(r"^[A-Za-z0-9._-]{1,64}$")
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

        def _send(self, status: int, body: bytes, route: str, started: float, request_id: str,
                  extra: dict) -> None:
            # Count before sending: once a client holds its response, the request is already in /metrics.
            duration = time.perf_counter() - started
            service.m_requests.inc(method=self.command, route=route, status=str(status))
            service.m_http_latency.observe(duration)
            log_event(LOGGER, "http_request", request_id, method=self.command, route=route, path=self.path,
                      status=status, duration_ms=round(duration * 1000, 3), **extra)
            self.send_response(status)
            self.send_header("Content-Type", "text/plain; version=0.0.4; charset=utf-8" if route == "/metrics"
                             else "application/json")
            self.send_header("Content-Length", str(len(body)))
            self.send_header("X-Request-ID", request_id)
            self.end_headers()
            self.wfile.write(body)

        def _body(self, raw: bytes) -> dict:
            try:
                data = json.loads(raw or b"{}")
            except (ValueError, UnicodeDecodeError):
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
                window = _number(query, "window_s", None, 1, 86_400)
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
                window = _number(query, "window_s", None, 1, 86_400)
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
                try:
                    out = service.plan_capacity(self._body(raw))
                except (TypeError, ValueError, ZeroDivisionError) as e:
                    raise BadRequest(str(e)) from None
                return "/plan", 200, _dump(out), {"instances_total": out["instances_total"]}
            if method == "GET" and path == "/queueing":
                try:
                    out = service.queueing(_number(query, "arrival_per_s", 0.0, 0, 1e9),
                                           _number(query, "service_ms", 10.0, 1e-6, 1e6),
                                           int(_number(query, "servers", 1, 1, 100_000)))
                except ValueError as e:
                    raise BadRequest(str(e)) from None
                return "/queueing", 200, _dump(out), {}
            known = {"/health", "/metrics", "/samples", "/percentiles", "/slo", "/series", "/shards", "/rebalance",
                     "/plan", "/queueing"}
            if path in known:
                return path, 405, _dump({"error": "method not allowed"}), {}
            return "unknown", 404, _dump({"error": "unknown route"}), {}

        def _handle(self, method: str) -> None:
            started = time.perf_counter()
            given = self.headers.get("X-Request-ID", "")
            if _REQUEST_ID.match(given):
                request_id = given
            else:
                with id_lock:
                    request_id = f"req-{next(ids):06d}"
            url = urlsplit(self.path)
            try:
                length = int(self.headers.get("Content-Length", "0") or 0)
            except ValueError:
                length = -1
            if length < 0 or length > MAX_BODY:
                self.close_connection = True  # the body was not read, so the connection cannot be reused
                self._send(413 if length > MAX_BODY else 400, _dump({"error": "body too large or bad length"}),
                           url.path, started, request_id, {})
                return
            raw = self.rfile.read(length) if length else b""
            try:
                route, status, body, fields = self._route(method, url.path, parse_qs(url.query), raw, request_id)
            except BadRequest as e:
                route, status, body, fields = url.path, 400, _dump({"error": "bad_request", "message": str(e)}), {}
            self._send(status, body, route, started, request_id, fields)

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
