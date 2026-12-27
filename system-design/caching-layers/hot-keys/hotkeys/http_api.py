"""HTTP front end for :class:`~hotkeys.service.HotKeyService`.

Routes (JSON in and out, except ``/metrics``):

* ``GET /items/<key>``  -> 200 the value, its version and where it was served
  from (``near_cache``, ``shard``, ``copy``, ``replica``, ``origin``), also in the
  ``X-Cache-Source`` and ``X-Item-Version`` headers. Optional query
  ``min_version=<n>`` (monotonic reads for a session); 409 when the origin has
  no such version yet. Optional header ``X-Client-Id``: reads are then rate
  limited per (client, key); 429 with ``Retry-After: 1`` when the bucket is
  empty. The caller writes that header, so it is only a stand-in for an
  identity that is checked (a login, an API key). 503 with ``Retry-After: 1``
  when the cache node shed the read (overloaded).
* ``PUT /items/<key>``  -> 200 the new version and how many copies were updated.
* ``POST /like/<key>``  -> 200 one like on a sharded counter, with the aggregated count; 503 if shed.
* ``GET /likes/<key>``  -> 200 the aggregated count, its age and the number of sub-counters; 503 when
  the nodes shed the first aggregation (later ones fall back to the last count).
* ``GET /hot``          -> 200 the published hot keys (rate, owner shard, copies, replicas) and the
  detectors' top candidates.
* ``GET /health``       -> ``{"status": "ok"}``
* ``GET /metrics``      -> Prometheus text format (version 0.0.4)

Keys are 1 to 128 characters of letters, digits and ``. _ : -`` (``#`` is
reserved for copies and sub-counters). Every response carries an
``X-Request-ID`` (the caller's, if it is short and plain, otherwise a new
``req-000001``) and every request writes one JSON log line with it, the
route, the status, the client, the key and the source that served it. Errors are JSON
too: 400 bad request, 405 wrong method, 408 body too slow, 411 chunked body,
413 body too large, 500 unexpected failure (logged with its traceback). After
a request whose body was not read to its end the connection is closed, so the
rest of the body is never taken for the next request.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import itertools
import json
import logging
import re
import socket
import threading
import time
from email.errors import FirstHeaderLineIsContinuationDefect, MissingHeaderBodySeparatorDefect
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any
from urllib.parse import parse_qs, unquote, urlsplit

from hotkeys.clock import SystemClock
from hotkeys.metrics import log_event
from hotkeys.service import Config, HotKeyService

#: Port used by ``make run`` and ``make run-all`` (assigned to this lesson).
DEFAULT_PORT = 18115

LOGGER = logging.getLogger("hotkeys.http")

#: Seconds without a byte from the client after which a connection is closed: an idle one holds a thread.
SOCKET_TIMEOUT_S = 10

#: Bodies are read and thrown away (no route uses one); beyond this many bytes the answer is 413.
MAX_BODY_BYTES = 65_536

# Always used with fullmatch: ``$`` would also accept a newline at the end.
_REQUEST_ID = re.compile(r"[A-Za-z0-9._-]{1,64}")
_KEY = re.compile(r"[A-Za-z0-9._:-]{1,128}")
_CLIENT_ID = re.compile(r"[\x21-\x7e]{1,128}")
_NUMBER = re.compile(r"[0-9]{1,18}")

#: Header lines at which Python's parser stops or which it skips: what they, or the lines after them, say is lost.
#: (Its other "defects" are mostly about multipart bodies, which it does not see here.)
_BROKEN_HEADERS = (MissingHeaderBodySeparatorDefect, FirstHeaderLineIsContinuationDefect)

#: The methods each route accepts, for the ``Allow`` header of a 405.
_ALLOW = {"/health": "GET", "/metrics": "GET", "/hot": "GET", "/items/{key}": "GET, PUT", "/like/{key}": "POST",
          "/likes/{key}": "GET"}
_METHODS = ("GET", "POST", "PUT", "DELETE", "HEAD", "OPTIONS", "PATCH")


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
        timeout = SOCKET_TIMEOUT_S

        def _send(self, status: int, body: bytes, route: str, started: float, request_id: str, key: str | None,
                  source: str | None, headers: list[tuple[str, str]]) -> None:
            # Count before sending: once a client holds its response, the request is already in /metrics.
            duration = time.perf_counter() - started
            method = self.command or ""  # None when the request line was not readable
            service.m_requests.inc(method=method if method in _METHODS else "other", route=route, status=str(status))
            service.m_http_latency.observe(duration)
            log_event(LOGGER, "http_request", request_id, method=method, route=route, path=self.path,
                      status=status, client=self._client(), key=key, source=source,
                      duration_ms=round(duration * 1000, 3))
            self.send_response(status)
            self.send_header("Content-Type", "text/plain; version=0.0.4; charset=utf-8" if route == "/metrics"
                             else "application/json")
            self.send_header("Content-Length", str(len(body)))
            self.send_header("X-Request-ID", request_id)
            for name, value in headers:
                self.send_header(name, value)
            if self.close_connection:
                self.send_header("Connection", "close")
            self.end_headers()
            if method != "HEAD":  # an answer to HEAD has no body
                self.wfile.write(body)

        def _client(self) -> str | None:
            given = self.headers.get("X-Client-Id") if self.headers is not None else None
            return given if given and _CLIENT_ID.fullmatch(given) else None

        def _read_body(self) -> tuple[int, str] | None:
            """Read the body away, so keep-alive stays in sync; ``(status, error)`` when that is not possible."""
            # "Content-Length : 5", a line without a colon or a bare carriage return can end the headers early for the
            # parser (what is left becomes the payload): there may be a body that we do not know of.
            if getattr(self.headers, "get_payload", str)() or any(
                    isinstance(defect, _BROKEN_HEADERS) for defect in getattr(self.headers, "defects", ())):
                return 400, "invalid_headers"
            if self.headers.get("Transfer-Encoding") is not None:
                return 411, "length_required"
            # "GET /path" without an HTTP version has no headers; newer Pythons then set a plain dict.
            all_lengths = self.headers.get_all("Content-Length", ["0"]) if self.headers else ["0"]
            lengths = {given.strip() for given in all_lengths}
            if len(lengths) != 1 or not _NUMBER.fullmatch(length := lengths.pop()):
                return 400, "invalid_content_length"
            if int(length) > MAX_BODY_BYTES:
                return 413, "body_too_large"
            try:
                if len(self.rfile.read(int(length))) < int(length):
                    return 400, "incomplete_body"
            except TimeoutError:
                return 408, "body_timeout"
            return None

        def _throw_away_rest(self) -> None:
            """Closing while the client still sends resets the connection, and it may lose the answer.

            So say "no more from here" and read away what still comes, for two seconds at most.
            """
            try:
                self.connection.shutdown(socket.SHUT_WR)
                give_up = time.monotonic() + 2.0
                while (left := give_up - time.monotonic()) > 0:
                    self.connection.settimeout(left)
                    if not self.connection.recv(65_536):
                        break
            except OSError:
                pass  # the client is gone

        def _route(self, method: str, parts: list[str], query: dict) -> tuple[str, int, bytes, str | None, list]:
            """Returns ``(route, status, body, source, extra headers)``."""
            if parts in (["health"], ["metrics"], ["hot"]):
                route = f"/{parts[0]}"
            elif len(parts) == 2 and parts[0] in ("items", "like", "likes"):
                route = f"/{parts[0]}/{{key}}"
            else:
                return "unknown", 404, _dump({"error": "unknown route"}), None, []
            if method not in _ALLOW[route].split(", "):
                return route, 405, _dump({"error": "method not allowed"}), None, [("Allow", _ALLOW[route])]
            if route == "/health":
                return route, 200, _dump({"status": "ok"}), None, []
            if route == "/metrics":
                service.refresh_metrics()
                return route, 200, service.registry.expose().encode(), None, []
            if route == "/hot":
                return route, 200, _dump(service.hot_view()), None, []
            key = parts[1]
            if not _KEY.fullmatch(key):
                return route, 400, _dump({"error": "invalid_key",
                                          "message": "1 to 128 of letters, digits and . _ : -"}), None, []
            if parts[0] == "items" and method == "GET":
                min_version = query.get("min_version", ["0"])[0]
                if not _NUMBER.fullmatch(min_version):
                    return route, 400, _dump({"error": "invalid_min_version"}), None, []
                client = self._client()
                if client is None and self.headers.get("X-Client-Id"):
                    return route, 400, _dump({"error": "invalid_client_id",
                                              "message": "1 to 128 printable ASCII characters, no spaces"}), None, []
                r = service.get_item(key, client=client, min_version=int(min_version))
                if r.status == "rate_limited":
                    return route, 429, _dump({"error": "rate_limited", "key": key}), "rate_limited", \
                        [("Retry-After", "1")]
                if r.status == "overloaded":
                    return route, 503, _dump({"error": "overloaded", "key": key, "node": r.node}), "overloaded", \
                        [("Retry-After", "1")]
                if r.status == "version_unknown":
                    return route, 409, _dump({"error": "version_unknown", "key": key, "version": r.version}), \
                        "version_unknown", []
                return route, 200, _dump(r.view()), r.source, [("X-Cache-Source", r.source),
                                                                ("X-Item-Version", str(r.version))]
            if parts[0] == "items":
                return route, 200, _dump(service.put_item(key).view()), None, []
            if parts[0] == "like":
                status, index, _ = service.like(key)
                if status != "ok":
                    return route, 503, _dump({"error": "overloaded", "key": key}), None, [("Retry-After", "1")]
                return route, 200, _dump({"key": key, "sub_counter": index,
                                          "likes": service.likes(key)["likes"]}), None, []
            count = service.likes(key)
            if count["likes"] is None:
                return route, 503, _dump({"error": "overloaded", "key": key}), None, [("Retry-After", "1")]
            return route, 200, _dump(count), None, []

        def _request_id(self) -> str:
            given = self.headers.get("X-Request-ID", "") if self.headers is not None else ""
            if _REQUEST_ID.fullmatch(given):
                return given
            with id_lock:
                return f"req-{next(ids):06d}"

        def _answer(self, started: float, request_id: str) -> None:
            refused = self._read_body()
            if refused is not None:
                self.close_connection = True  # what is left of the body must not be read as the next request
                self._send(refused[0], _dump({"error": refused[1]}), "unknown", started, request_id, None, None, [])
                self._throw_away_rest()
                return
            try:
                url = urlsplit(self.path)
                query = parse_qs(url.query)
            except ValueError:  # for example "GET http://[/x"
                self._send(400, _dump({"error": "invalid_target"}), "unknown", started, request_id, None, None, [])
                return
            parts = [unquote(p) for p in url.path.strip("/").split("/") if p]
            try:
                route, status, body, source, headers = self._route(self.command, parts, query)
            except Exception:  # a defect: the client still gets an answer, the log gets the traceback
                LOGGER.exception("request %s failed", request_id)
                self.close_connection = True
                route, status, body, source, headers = "unknown", 500, _dump({"error": "internal"}), None, []
            key = parts[1] if len(parts) == 2 else None
            self._send(status, body, route, started, request_id, key, source, headers)

        def handle_one_request(self) -> None:
            """One request of a keep-alive connection; nothing of the one before may leak into its answer."""
            self.headers, self.path = None, ""
            try:
                super().handle_one_request()
            except ConnectionError:  # the client hung up; there is nobody left to answer
                self.close_connection = True

        def _handle(self) -> None:
            self._answer(time.perf_counter(), self._request_id())

        # http.server looks these names up; every method is routed, so a wrong one gets the JSON 405.
        do_GET = do_POST = do_PUT = do_DELETE = do_HEAD = do_OPTIONS = do_PATCH = _handle

        def send_error(self, code: int, message: str | None = None, explain: str | None = None) -> None:
            """What http.server refuses itself (bad request line, unknown method, huge headers), in our shape."""
            self.close_connection = True
            self._send(int(code), _dump({"error": "bad_request", "message": message or ""}), "unknown",
                       time.perf_counter(), self._request_id(), None, None, [])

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
    """What ``make run`` serves: 16 nodes of 1,000 ops/s and the default mitigations, 100 reads/s per (client, key).

    Near cache, key splitting, coalescing and sharded counters are on; read
    replicas (``hot_replicas``) are the one mitigation that is off.
    """
    return HotKeyService(SystemClock(), Config(rate_limit_per_s=100.0, rate_limit_burst=20.0))


if __name__ == "__main__":  # pragma: no cover - manual demo
    logging.basicConfig(level=logging.INFO, format="%(message)s")
    srv = make_server(demo_service(), port=DEFAULT_PORT)
    print(f"serving on http://127.0.0.1:{DEFAULT_PORT}: GET|PUT /items/<key>, POST /like/<key>, GET /likes/<key>, "
          "GET /hot, /health, /metrics  (Ctrl-C to stop)", flush=True)
    srv.serve_forever()
