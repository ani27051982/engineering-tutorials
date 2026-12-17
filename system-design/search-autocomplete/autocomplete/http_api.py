"""HTTP front end for the autocomplete services (:class:`~autocomplete.service.AutocompleteService`,
:class:`~autocomplete.scaled.ScaledAutocomplete`).

Routes (JSON out, except ``/metrics``):

* ``GET /suggest?q=<prefix>&k=5&fuzzy=1[&user=<id>]`` -> ``{"prefix", "suggestions": [{"query",
  "score", "fuzzy", "matched_prefix"[, "source"]}], "shards", "version", ...}``, with a
  ``Cache-Control`` header (short prefixes are cacheable at the edge, personal answers are private)
* ``POST /queries`` body ``{"query": "..."[, "user": "..."]}`` -> ``202 {"logged": "<normalised>"}``:
  a search was made; it counts from the next rebuild (and at once for trending and the user's history)
* ``POST /rebuild`` -> the new snapshot; ``409`` with the problems if validation refused it
* ``POST /rollback`` (scaled service) -> serve the previous snapshot again
* ``POST /blocklist`` body ``{"term": "..."}`` (scaled service) -> block at query time, purge the edge cache
* ``GET /shards``, ``GET /stats`` -> layout, counters and the current snapshot
* ``GET /metrics`` -> Prometheus text format (version 0.0.4)

``GET /suggest`` is called on every keystroke, so it is a pure read of the
current snapshot: no locks shared with logging or rebuilding.

Every response carries an ``X-Request-ID`` (the caller's, if it is short and
plain, otherwise a new ``req-000001``) and every request writes one JSON log
line with it, the route, the status and the duration.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import itertools
import json
import logging
import re
import threading
import time
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any
from urllib.parse import parse_qs, urlsplit

from autocomplete.cluster import DeployRejected
from autocomplete.edge import cache_control
from autocomplete.metrics import log_event
from autocomplete.text import normalize_prefix

#: Port used by ``make run`` and ``make run-all`` (assigned to this lesson).
DEFAULT_PORT = 18015

LOGGER = logging.getLogger("autocomplete.http")

_REQUEST_ID = re.compile(r"^[A-Za-z0-9._-]{1,64}$")

_KNOWN = {"/suggest", "/queries", "/rebuild", "/rollback", "/blocklist", "/shards", "/stats", "/metrics"}


class _Conflict(Exception):
    def __init__(self, body: dict) -> None:
        super().__init__(body.get("error", "conflict"))
        self.body = body


def _make_handler(service) -> type[BaseHTTPRequestHandler]:
    """Build a handler class bound to ``service`` (http.server wants a class)."""
    ids = itertools.count(1)
    scaled = getattr(service, "supports_users", False)

    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"
        # Headers and body go out in two writes; with Nagle's algorithm on, the
        # body then waits for the client's delayed ACK (about 40 ms on Linux)
        # on every keep-alive request. TCP_NODELAY removes that stall.
        disable_nagle_algorithm = True

        def _respond(self, status: HTTPStatus, payload: bytes, content_type: str, route: str, started: float,
                     request_id: str, extra: dict[str, str]) -> None:
            # Count before sending: once a client holds its response, the
            # request is already in /metrics.
            duration = time.perf_counter() - started
            service.m_requests.inc(method=self.command, route=route, status=str(int(status)))
            service.m_latency.observe(duration)
            log_event(LOGGER, "http_request", request_id, method=self.command, route=route, path=self.path,
                      status=int(status), duration_ms=round(duration * 1000, 3))
            self.send_response(status)
            self.send_header("Content-Type", content_type)
            self.send_header("Content-Length", str(len(payload)))
            self.send_header("X-Request-ID", request_id)
            for name, value in extra.items():
                self.send_header(name, value)
            self.end_headers()
            self.wfile.write(payload)

        def _body(self) -> dict:
            body = json.loads(self._raw or b"{}")
            if not isinstance(body, dict):
                raise ValueError("expected a JSON object")
            return body

        def _suggest(self, params: dict[str, list[str]]) -> tuple[Any, dict[str, str]]:
            if "q" not in params:
                raise ValueError("missing query parameter q")
            k = int(params.get("k", ["5"])[0])
            fuzzy = params.get("fuzzy", ["1"])[0] not in ("0", "false", "no")
            user = params.get("user", [""])[0] or None
            if scaled:
                body = service.suggest(params["q"][0], k, fuzzy, user=user)
                header = body.pop("cache_control")
            else:
                body = service.suggest(params["q"][0], k, fuzzy)
                header = cache_control(normalize_prefix(params["q"][0]))
            return body, {"Cache-Control": header, "X-Index-Version": str(body["version"])}

        def _route(self, method: str, path: str, query: str) -> tuple[str, HTTPStatus, Any, dict[str, str]]:
            """Dispatch; returns ``(route label, status, body, extra headers)``. ``body`` is str for /metrics."""
            params = parse_qs(query, keep_blank_values=True)
            if method == "GET" and path == "/suggest":
                body, headers = self._suggest(params)
                return "/suggest", HTTPStatus.OK, body, headers
            if method == "POST" and path == "/queries":
                body = self._body()
                q, user = body.get("query"), body.get("user")
                if not isinstance(q, str) or (user is not None and not isinstance(user, str)):
                    raise ValueError('body must be {"query": "..."} with an optional "user"')
                logged = service.record(q, user) if scaled else service.record(q)
                if logged is None:
                    raise ValueError("the query is empty after normalisation")
                return "/queries", HTTPStatus.ACCEPTED, {"logged": logged}, {}
            if method == "POST" and path == "/rebuild":
                try:
                    return "/rebuild", HTTPStatus.OK, service.rebuild(), {}
                except DeployRejected as err:
                    raise _Conflict({"error": "rebuild rejected", "version": err.version,
                                     "problems": err.problems}) from err
            if scaled and method == "POST" and path == "/rollback":
                try:
                    return "/rollback", HTTPStatus.OK, service.rollback(), {}
                except RuntimeError as err:
                    raise _Conflict({"error": str(err)}) from err
            if scaled and method == "POST" and path == "/blocklist":
                term = self._body().get("term")
                if not isinstance(term, str):
                    raise ValueError('body must be {"term": "..."}')
                return "/blocklist", HTTPStatus.OK, service.block(term), {}
            if method == "GET" and path == "/shards":
                return "/shards", HTTPStatus.OK, {"shards": service.describe()["shards"]}, {}
            if method == "GET" and path == "/stats":
                return "/stats", HTTPStatus.OK, service.stats(), {}
            if method == "GET" and path == "/metrics":
                return "/metrics", HTTPStatus.OK, service.registry.expose(), {}
            return "unknown", HTTPStatus.NOT_FOUND, {"error": "unknown route"}, {}

        def _handle(self, method: str) -> None:
            started = time.perf_counter()
            given = self.headers.get("X-Request-ID", "")
            # Accept the caller's id only if it is short and plain, so it can be logged safely.
            request_id = given if _REQUEST_ID.match(given) else f"req-{next(ids):06d}"
            url = urlsplit(self.path)
            path = url.path.rstrip("/") or "/"
            route, headers = "unknown", {}
            try:
                # Read the whole body first, even on routes that ignore it: bytes left
                # unread would be parsed as the start of the next request on this
                # keep-alive connection (see test_body_of_a_post_without_fields_is_consumed).
                self._raw = self.rfile.read(max(0, int(self.headers.get("Content-Length", "0"))))
                route, status, body, headers = self._route(method, path, url.query)
            except _Conflict as err:
                status, body = HTTPStatus.CONFLICT, err.body
            except (ValueError, TypeError) as err:  # also bad JSON, bad k, bad Content-Length
                status, body = HTTPStatus.BAD_REQUEST, {"error": str(err)}
            if route == "unknown" and path in _KNOWN:
                route = path  # an error before dispatch finished: label by path (a fixed set, no user data)
            if isinstance(body, str):
                self._respond(status, body.encode(), "text/plain; version=0.0.4; charset=utf-8", route, started,
                              request_id, headers)
            else:
                self._respond(status, json.dumps(body, sort_keys=True).encode(), "application/json", route,
                              started, request_id, headers)

        def do_GET(self) -> None:  # noqa: N802 - name fixed by http.server
            self._handle("GET")

        def do_POST(self) -> None:  # noqa: N802
            self._handle("POST")

        def log_message(self, format: str, *args: Any) -> None:  # noqa: A002
            """Silence the default access log: the structured line above replaces it."""

    return Handler


def make_server(service, host: str = "127.0.0.1", port: int = 0) -> ThreadingHTTPServer:
    """Create (not start) a server; ``port=0`` picks a free port."""
    server = ThreadingHTTPServer((host, port), _make_handler(service))
    server.daemon_threads = True
    return server


def serve_in_background(server: ThreadingHTTPServer, poll_interval: float = 0.05) -> threading.Thread:
    """Run ``serve_forever`` on a daemon thread; a short poll keeps shutdown fast."""
    thread = threading.Thread(target=server.serve_forever, kwargs={"poll_interval": poll_interval}, daemon=True)
    thread.start()
    return thread


def demo_service():
    """What ``make run`` serves: the scaled service over the seeded 7-day log, snapshot version 1."""
    from autocomplete.aggregation import DAY_MS
    from autocomplete.clock import ShiftedClock
    from autocomplete.scaled import ScaledAutocomplete
    from autocomplete.workload import DAY0_MS, query_log

    # Start on the evening of day 7 of the log, so scores match the worked examples for the next six hours.
    service = ScaledAutocomplete(ShiftedClock(DAY0_MS + 7 * DAY_MS - 6 * 3_600_000), shards=4, replicas_per_shard=2,
                                 trending_kwargs={"bucket_ms": 10_000, "window_buckets": 6, "min_users": 3})
    service.ingest(query_log())
    service.rebuild()
    return service


if __name__ == "__main__":  # pragma: no cover - manual demo
    logging.basicConfig(level=logging.INFO, format="%(message)s")
    srv = make_server(demo_service(), port=DEFAULT_PORT)
    print(f"serving on http://127.0.0.1:{DEFAULT_PORT} (try /suggest?q=wea, /suggest?q=amzon, /metrics)  "
          "(Ctrl-C to stop)", flush=True)
    srv.serve_forever()
