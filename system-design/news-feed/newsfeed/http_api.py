"""HTTP front end for :class:`~newsfeed.service.NewsFeedService`.

Routes (JSON in and out, except ``/metrics``):

* ``POST /posts``                       body ``{"author", "text"}`` -> 201 the post
* ``DELETE /posts/<id>?author=<user>``  -> ``{"deleted": id}`` (400 without ``author``, 403 if it is someone else)
* ``PUT /follows/<follower>/<followee>`` -> ``{"followed": bool}``
* ``DELETE /follows/<follower>/<followee>`` -> ``{"unfollowed": bool}``
* ``POST /likes``                       body ``{"user", "post_id"}`` -> ``{"interactions": n}``
* ``POST /sessions/<user>``             the app opened: warm the timeline -> ``{"warmed": bool}``
* ``GET /feed/<user>?limit=20&cursor=...&hide_seen=1`` -> ``{"items", "next_cursor", "as_of", "ranking"}``
* ``GET /stats``                        -> posts, accounts in the follow graph and the fan-out work counters
* ``GET /metrics``                      -> Prometheus text format (version 0.0.4)

There is no login: whoever calls may act under any name. A real API takes the
user from the session or token and ignores a name in the request.

Errors are JSON too: 400 for bad input (including a malformed cursor), 403
for deleting someone else's post, 404 for an unknown route or post, 501 for
another method, 500 for a bug here (with the traceback in the log).

The connection is kept open for the next request, so the body is always read
before anything else, also where a route ignores it: a body left on the
connection would be taken for the next request. A request whose body cannot be
read (408, 411, 413, or 400 for a bad ``Content-Length`` or broken headers)
closes the connection. So does a request whose first line and headers take
longer than 10 seconds, and a connection that is idle for that long.

Every response carries an ``X-Request-ID`` (the caller's, if it is short and
plain, otherwise a new ``req-000001``) and every request writes one JSON log
line with it, the route, the status and the duration.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import io
import itertools
import json
import logging
import re
import socket
import threading
import time
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any
from urllib.parse import parse_qs, unquote, urlsplit

from newsfeed.clock import SystemClock
from newsfeed.metrics import log_event
from newsfeed.pipeline import CircuitBreaker, RankingPipeline
from newsfeed.ranking import AffinityStore, FeedRanker
from newsfeed.service import NewsFeedService, scaled_fanout

#: Port used by ``make run`` and ``make run-all`` (assigned to this lesson).
DEFAULT_PORT = 18014

#: Largest request body accepted, in bytes. The largest valid post is a few KB.
MAX_BODY_BYTES = 64 * 1024

#: The head of a request must arrive within this time, and so must its body. An idle connection is closed after it.
REQUEST_TIMEOUT_S = 10.0

#: After a refusal, read away at most this much, for at most this long, of what the client still sends.
LINGER_BYTES, LINGER_S = 1_000_000, 1.0

LOGGER = logging.getLogger("newsfeed.http")

_REQUEST_ID = re.compile(r"[A-Za-z0-9._-]{1,64}")
_DIGITS = re.compile(r"[0-9]+")
_METHODS = frozenset({"GET", "POST", "PUT", "DELETE"})
_RESOURCES = frozenset({"feed", "posts", "likes", "follows", "sessions"})


class _Refused(Exception):
    """The body cannot be read, so the connection cannot be used for another request."""

    def __init__(self, status: HTTPStatus, message: str) -> None:
        super().__init__(message)
        self.status = status


class _RequestReader(io.RawIOBase):
    """Reads the socket until a deadline: :meth:`restart` sets it for the head of a request, then for its body.

    A plain socket timeout starts again with every read, so a client that
    sends one byte every few seconds could hold its thread for hours.
    """

    def __init__(self, sock: socket.socket, seconds: float) -> None:
        super().__init__()
        self._sock, self._seconds = sock, seconds
        self.restart()

    def restart(self) -> None:
        """What comes next has the full time again."""
        self._until = time.monotonic() + self._seconds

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


def _json_object(raw: bytes) -> dict:
    """Parse a request body (empty counts as ``{}``); ``ValueError`` unless it is a JSON object."""
    try:
        body = json.loads(raw or b"{}")
    except RecursionError:
        raise ValueError("the JSON is nested too deeply") from None
    if not isinstance(body, dict):
        raise ValueError("expected a JSON object")
    return body


def _make_handler(service: NewsFeedService, request_timeout_s: float) -> type[BaseHTTPRequestHandler]:
    """Build a handler class bound to ``service`` (http.server wants a class)."""
    ids = itertools.count(1)

    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"
        # Headers and body go out in two writes; with Nagle's algorithm on, the
        # body then waits for the client's delayed ACK (about 40 ms on Linux)
        # on every keep-alive request. TCP_NODELAY removes that stall.
        disable_nagle_algorithm = True
        timeout = request_timeout_s  # for the socket; the deadline for a whole request is in _RequestReader

        def setup(self) -> None:
            super().setup()
            self.rfile.close()
            self._reader = _RequestReader(self.connection, request_timeout_s)
            self.rfile = io.BufferedReader(self._reader)

        def handle_one_request(self) -> None:
            self._reader.restart()
            # http.server keeps these from the previous request on the connection; send_error must not use them.
            self.command = self.path = self.headers = None
            super().handle_one_request()

        def _new_request_id(self) -> str:
            given = self.headers.get("X-Request-ID", "") if self.headers else ""
            # Accept the caller's id only if it is short and plain, so it can be logged safely.
            return given if _REQUEST_ID.fullmatch(given) else f"req-{next(ids):06d}"

        def _respond(self, status: HTTPStatus, answer: Any, route: str, started: float, request_id: str,
                     close: bool = False) -> None:
            """Count, log and send ``answer`` (str: the metrics text, otherwise JSON)."""
            if isinstance(answer, str):
                payload, content_type = answer.encode(), "text/plain; version=0.0.4; charset=utf-8"
            else:
                payload, content_type = json.dumps(answer, sort_keys=True).encode(), "application/json"
            # Count before sending: once a client holds its response, the
            # request is already in /metrics (counting after the write let a
            # fast client scrape /metrics before the count landed).
            duration = time.perf_counter() - started
            # A client can invent methods, so an unknown one must not become a metric label.
            method = self.command if self.command in _METHODS else "other"
            service.m_requests.inc(method=method, route=route, status=str(int(status)))
            service.m_latency.observe(duration)
            log_event(LOGGER, "http_request", request_id, method=self.command, route=route, path=self.path,
                      status=int(status), duration_ms=round(duration * 1000, 3))
            try:
                self.send_response(status)
                self.send_header("Content-Type", content_type)
                self.send_header("Content-Length", str(len(payload)))
                self.send_header("X-Request-ID", request_id)
                if close:
                    self.send_header("Connection", "close")  # also ends the loop over this connection
                self.end_headers()
                if self.command != "HEAD":
                    self.wfile.write(payload)
                if close:
                    self._linger()
            except ConnectionError:
                self.close_connection = True  # the client has gone

        def _linger(self) -> None:
            """Read away what the client is still sending: closing on unread data can destroy the answer."""
            deadline, left = time.monotonic() + LINGER_S, LINGER_BYTES
            try:
                self.connection.shutdown(socket.SHUT_WR)
                while left > 0 and (wait := deadline - time.monotonic()) > 0:
                    self.connection.settimeout(wait)
                    chunk = self.connection.recv(65_536)
                    if not chunk:
                        break
                    left -= len(chunk)
            except OSError:
                pass  # time is up, or the client has gone: close now

        def send_error(self, code: int, message: str | None = None, explain: str | None = None) -> None:
            """What http.server refuses itself (a bad request line, PATCH, ...), answered like our own errors."""
            status = HTTPStatus(code)
            self.request_version = self.protocol_version  # it may be unset, and then no status line would go out
            self._respond(status, {"error": (message or status.phrase)[:200]}, "unknown", time.perf_counter(),
                          self._new_request_id(), close=True)

        def _parts(self) -> tuple[list[str], dict[str, list[str]]]:
            url = urlsplit(self.path)
            return [unquote(p) for p in url.path.strip("/").split("/")], parse_qs(url.query)

        def _read_body(self) -> bytes:
            """The whole body, or :class:`_Refused` if where it ends is unclear, it is too large or cut short."""
            if self.request_version == "HTTP/0.9":  # "GET /path" and nothing else: no headers, no body
                return b""
            if self.headers.defects or self.headers.get_payload():
                # "Content-Length : 5", a line without a colon or a bare carriage return can end the headers early
                # for the parser (what is left becomes the payload): the length is lost.
                raise _Refused(HTTPStatus.BAD_REQUEST, "malformed headers")
            if self.headers.get("Transfer-Encoding") is not None:
                raise _Refused(HTTPStatus.LENGTH_REQUIRED, "send a Content-Length, not a Transfer-Encoding")
            given = [value.strip() for value in self.headers.get_all("Content-Length", ["0"])]
            if len(given) != 1 or not _DIGITS.fullmatch(given[0]):
                raise _Refused(HTTPStatus.BAD_REQUEST, "invalid Content-Length")
            digits = given[0].lstrip("0") or "0"
            if len(digits) > 9 or int(digits) > MAX_BODY_BYTES:
                raise _Refused(HTTPStatus.REQUEST_ENTITY_TOO_LARGE, f"the body is limited to {MAX_BODY_BYTES} bytes")
            self._reader.restart()  # the head may have used up most of its time
            try:
                body = self.rfile.read(int(digits))
            except TimeoutError:
                raise _Refused(HTTPStatus.REQUEST_TIMEOUT, "the body did not arrive in time") from None
            except ConnectionError:
                raise _Refused(HTTPStatus.BAD_REQUEST, "the client went away before the body was complete") from None
            if len(body) < int(digits):
                raise _Refused(HTTPStatus.BAD_REQUEST, "the body is shorter than its Content-Length")
            return body

        def _route(self, method: str, parts: list[str], query: dict[str, list[str]],
                   raw: bytes) -> tuple[str, HTTPStatus, Any]:
            """Dispatch; returns ``(route label, status, body)``. ``body`` is str for /metrics."""
            if method == "GET" and parts == ["metrics"]:
                return "/metrics", HTTPStatus.OK, service.registry.expose()
            if method == "GET" and parts == ["stats"]:
                return "/stats", HTTPStatus.OK, service.stats()
            if method == "GET" and len(parts) == 2 and parts[0] == "feed":
                limit = int(query.get("limit", ["20"])[0])
                hide_seen = query.get("hide_seen", ["0"])[0] in ("1", "true")
                page = service.feed(parts[1], limit, query.get("cursor", [None])[0], hide_seen)
                return "/feed/{user}", HTTPStatus.OK, page.as_dict()
            if method == "POST" and parts == ["posts"]:
                body = _json_object(raw)
                return "/posts", HTTPStatus.CREATED, service.publish(body.get("author"), body.get("text")).as_dict()
            if method == "DELETE" and len(parts) == 2 and parts[0] == "posts":
                if "author" not in query:
                    raise ValueError("say who deletes the post: ?author=<user>")
                post = service.delete_post(int(parts[1]), query["author"][0])
                return "/posts/{id}", HTTPStatus.OK, {"deleted": post.post_id}
            if method == "POST" and parts == ["likes"]:
                body = _json_object(raw)
                count = service.like(body.get("user"), body.get("post_id"))
                return "/likes", HTTPStatus.OK, {"interactions": count}
            if method == "POST" and len(parts) == 2 and parts[0] == "sessions":
                return "/sessions/{user}", HTTPStatus.OK, {"warmed": service.session_start(parts[1])}
            if method in ("PUT", "DELETE") and len(parts) == 3 and parts[0] == "follows":
                if method == "PUT":
                    body = {"followed": service.follow(parts[1], parts[2])}
                else:
                    body = {"unfollowed": service.unfollow(parts[1], parts[2])}
                return "/follows/{follower}/{followee}", HTTPStatus.OK, body
            return "unknown", HTTPStatus.NOT_FOUND, {"error": "unknown route"}

        def _handle(self, method: str) -> None:
            started = time.perf_counter()
            request_id = self._new_request_id()
            route, close = "unknown", False
            try:
                raw = self._read_body()
                parts, query = self._parts()
                route, status, body = self._route(method, parts, query, raw)
            except _Refused as err:
                status, body, close = err.status, {"error": str(err)}, True
            except KeyError as err:
                status, body = HTTPStatus.NOT_FOUND, {"error": f"no such post {err.args[0]}"}
            except PermissionError as err:
                status, body = HTTPStatus.FORBIDDEN, {"error": str(err)}
            except ValueError as err:
                status, body = HTTPStatus.BAD_REQUEST, {"error": str(err)}
            except Exception:
                LOGGER.exception("request %s failed", request_id)
                status, body = HTTPStatus.INTERNAL_SERVER_ERROR, {"error": "internal error"}
            resource = re.split("[/?]", self.path.lstrip("/"), maxsplit=1)[0]
            if route == "unknown" and resource in _RESOURCES:
                route = f"/{resource}"  # an error before dispatch finished: label by resource
            self._respond(status, body, route, started, request_id, close)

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


def make_server(service: NewsFeedService, host: str = "127.0.0.1", port: int = 0,
                request_timeout_s: float = REQUEST_TIMEOUT_S) -> ThreadingHTTPServer:
    """Create (not start) a server; ``port=0`` picks a free port."""
    server = ThreadingHTTPServer((host, port), _make_handler(service, request_timeout_s))
    server.daemon_threads = True
    return server


def serve_in_background(server: ThreadingHTTPServer, poll_interval: float = 0.05) -> threading.Thread:
    """Run ``serve_forever`` on a daemon thread; a short poll keeps shutdown fast."""
    thread = threading.Thread(target=server.serve_forever, kwargs={"poll_interval": poll_interval}, daemon=True)
    thread.start()
    return thread


def demo_service() -> NewsFeedService:
    """What ``make run`` serves: the scaled fan-out, threshold 3, workers on a background thread.

    Celebrity timelines are cached for 250 ms, and ranking has its 30 ms
    timeout and circuit breaker. The feature store here is a dict in this
    process that answers in 0 ms, so neither ever trips in the demo.
    """
    clock = SystemClock()
    service = NewsFeedService(
        clock,
        fanout_factory=scaled_fanout(celebrity_threshold=3, shards=4, partitions=8, batch_size=100,
                                     hot_cache_ttl_ms=250),
        pipeline=RankingPipeline(FeedRanker(AffinityStore()), timeout_ms=30, breaker=CircuitBreaker(clock)),
        auto_drain=False,
    )
    service.start_workers()
    return service


if __name__ == "__main__":  # pragma: no cover - manual demo
    logging.basicConfig(level=logging.INFO, format="%(message)s")
    srv = make_server(demo_service(), port=DEFAULT_PORT)
    print(f"serving on http://127.0.0.1:{DEFAULT_PORT}/feed/<user>, /posts, /follows, /likes, /sessions, "
          "/stats, /metrics  (Ctrl-C to stop)", flush=True)
    srv.serve_forever()
