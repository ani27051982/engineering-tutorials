"""HTTP front end for the autocomplete services (:class:`~autocomplete.service.AutocompleteService`,
:class:`~autocomplete.scaled.ScaledAutocomplete`).

Routes (JSON out, except ``/metrics``):

* ``GET /suggest?q=<prefix>&k=5&fuzzy=1[&user=<id>]`` -> ``{"prefix", "suggestions": [{"query",
  "score", "fuzzy", "matched_prefix"[, "source"]}], "shards", "version", ...}``, with a
  ``Cache-Control`` header (short prefixes are cacheable at the edge, answers for a user are private)
* ``POST /queries`` body ``{"query": "..."[, "user": "..."]}`` -> ``202 {"logged": "<normalised>"}``:
  a search was made; it counts from the next rebuild (and at once for trending and the user's history)
* ``POST /rebuild`` -> the new snapshot; ``409`` with the problems if validation refused it
* ``POST /rollback`` (scaled service) -> serve the previous snapshot again
* ``POST /blocklist`` body ``{"term": "..."}`` (scaled service) -> block at query time, purge the edge cache
* ``GET /shards``, ``GET /stats`` -> layout, counters and the current snapshot
* ``GET /metrics`` -> Prometheus text format (version 0.0.4)

In the scaled service a ``user`` must be proven: both routes that take one
answer ``401`` without ``Authorization: Bearer <that user's token>``
(:mod:`autocomplete.identity`). A history is private, and trending counts
users, so neither can rest on a name that the caller types.

``/rebuild``, ``/rollback``, ``/blocklist``, ``/shards``, ``/stats`` and
``/metrics`` are for operators and have no sign-in here: the server listens on
the loopback address only. In production they belong on a separate port that
only operators can reach and must sign in to.

``GET /suggest`` is called on every keystroke, so it reads the current
snapshot and never waits for a build. The scaled service takes a few short
locks on the way (edge cache, trending, history, counters) that logging a
search takes too; none of them is held while an index is built.

Every answer to a GET or POST carries an ``X-Request-ID`` (the caller's, if it
is short and plain, otherwise a new ``req-000001``) and writes one JSON log
line with it, the route, the status and the duration.

A request must arrive completely within ``request_timeout_s`` (10 s) and its
body may have at most :data:`MAX_BODY_BYTES`; the same time limit ends an idle
keep-alive connection. When the server does not know where a body ends (a bad
``Content-Length``, a broken header line, chunked encoding) or does not want to
read it, it answers and closes the connection, because the bytes that are left
would be taken for the next request.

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
from email.errors import FirstHeaderLineIsContinuationDefect, MissingHeaderBodySeparatorDefect
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any
from urllib.parse import parse_qs, urlsplit

from autocomplete.cluster import DeployRejected
from autocomplete.edge import cache_control
from autocomplete.identity import UserTokens
from autocomplete.metrics import log_event
from autocomplete.text import normalize_prefix

#: Port used by ``make run`` and ``make run-all`` (assigned to this lesson).
DEFAULT_PORT = 18015

#: A search is one short line; anything near this size is not one.
MAX_BODY_BYTES = 64 * 1024

#: How long a request may take to arrive.
REQUEST_TIMEOUT_S = 10.0

#: Longer user names are refused (they are keys in the history and the trending counters).
MAX_USER_LENGTH = 64

LOGGER = logging.getLogger("autocomplete.http")

_REQUEST_ID = re.compile(r"^[A-Za-z0-9._-]{1,64}$")

#: Header lines at which Python's parser stops or which it skips: what they, or the lines after them, say is lost.
#: (Its other "defects" are mostly about multipart bodies, which it does not see here.)
_BROKEN_HEADERS = (MissingHeaderBodySeparatorDefect, FirstHeaderLineIsContinuationDefect)

_KNOWN = {"/suggest", "/queries", "/rebuild", "/rollback", "/blocklist", "/shards", "/stats", "/metrics"}


class _Refused(Exception):
    """An answer other than 2xx; ``close`` ends the connection because its next bytes cannot be trusted."""

    def __init__(self, status: HTTPStatus, body: dict, headers: dict[str, str] | None = None,
                 close: bool = False) -> None:
        super().__init__(body["error"])
        self.status = status
        self.body = body
        self.headers = headers or {}
        self.close = close


class _DeadlineReader(io.RawIOBase):
    """Reads a socket until ``deadline``. A plain socket timeout starts again with every byte that arrives."""

    def __init__(self, sock: socket.socket) -> None:
        self._sock = sock
        self.deadline = 0.0

    def readable(self) -> bool:
        return True

    def readinto(self, buffer) -> int:
        left = self.deadline - time.monotonic()
        if left <= 0:
            raise TimeoutError("the request did not arrive in time")
        self._sock.settimeout(left)
        return self._sock.recv_into(buffer)


def _make_handler(service, tokens: UserTokens, request_timeout_s: float) -> type[BaseHTTPRequestHandler]:
    """Build a handler class bound to ``service`` (http.server wants a class)."""
    ids = itertools.count(1)
    scaled = getattr(service, "supports_users", False)

    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"
        # Headers and body go out in two writes; with Nagle's algorithm on, the
        # body then waits for the client's delayed ACK (about 40 ms on Linux)
        # on every keep-alive request. TCP_NODELAY removes that stall.
        disable_nagle_algorithm = True

        def setup(self) -> None:
            super().setup()
            self.rfile.close()  # replaced by a reader that keeps one deadline for the whole request
            self._reader = _DeadlineReader(self.connection)
            self.rfile = io.BufferedReader(self._reader)

        def handle_one_request(self) -> None:
            self._reader.deadline = time.monotonic() + request_timeout_s
            try:
                self.rfile.peek(1)  # idle until the next request starts, which then gets the full time
                self._reader.deadline = time.monotonic() + request_timeout_s
                super().handle_one_request()
            except (ConnectionError, TimeoutError):  # idle too long, or gone: nobody to answer
                self.close_connection = True

        def _respond(self, status: HTTPStatus, payload: bytes, content_type: str, route: str, started: float,
                     request_id: str, extra: dict[str, str], origin: bool) -> None:
            # Count before sending: once a client holds its response, the
            # request is already in /metrics.
            duration = time.perf_counter() - started
            service.m_requests.inc(method=self.command, route=route, status=str(int(status)))
            service.m_latency.observe(duration)
            if origin:
                service.m_suggest_latency.observe(duration)
            log_event(LOGGER, "http_request", request_id, method=self.command, route=route, path=self.path,
                      status=int(status), duration_ms=round(duration * 1000, 3))
            self.connection.settimeout(request_timeout_s)
            self.send_response(status)
            self.send_header("Content-Type", content_type)
            self.send_header("Content-Length", str(len(payload)))
            self.send_header("X-Request-ID", request_id)
            for name, value in extra.items():
                self.send_header(name, value)
            self.end_headers()
            self.wfile.write(payload)
            if self._unread:
                self._drain()

        def _drain(self) -> None:
            """Read away (up to 1 MB, 1 s) what the client still sends on a connection that is closing.

            Closing a socket that holds unread bytes resets the connection, and
            the client could lose the answer that explains what was wrong.
            """
            try:
                self.connection.shutdown(socket.SHUT_WR)
                self._reader.deadline = time.monotonic() + 1.0
                left = 1024 * 1024
                while left > 0 and (chunk := self.rfile.read1(65_536)):
                    left -= len(chunk)
            except OSError:  # includes the timeout; the answer is out either way
                pass

        def _read_body(self) -> bytes:
            """The whole request body, also on routes that ignore it.

            Bytes left unread would be parsed as the start of the next request on
            this keep-alive connection (see test_body_of_a_post_without_fields_is_consumed).
            """
            # "Content-Length : 5", a line without a colon or a bare carriage return can end the headers early for the
            # parser (what is left becomes the payload): there may be a body that we do not know of.
            if getattr(self.headers, "get_payload", str)() or any(
                    isinstance(defect, _BROKEN_HEADERS) for defect in getattr(self.headers, "defects", ())):
                raise _Refused(HTTPStatus.BAD_REQUEST, {"error": "bad header line"}, close=True)
            if "Transfer-Encoding" in self.headers:
                raise _Refused(HTTPStatus.LENGTH_REQUIRED, {"error": "send a Content-Length, not chunks"}, close=True)
            # "GET /path" without an HTTP version has no headers; newer Pythons then set a plain dict.
            given = {v.strip() for v in (self.headers.get_all("Content-Length", ["0"]) if self.headers else ["0"])}
            length = given.pop()
            if given or not (length.isascii() and length.isdigit()):
                raise _Refused(HTTPStatus.BAD_REQUEST, {"error": "bad Content-Length"}, close=True)
            if len(length) > 18 or int(length) > MAX_BODY_BYTES:
                raise _Refused(HTTPStatus.REQUEST_ENTITY_TOO_LARGE,
                               {"error": f"the body may have at most {MAX_BODY_BYTES} bytes"}, close=True)
            try:
                raw = self.rfile.read(int(length))
            except TimeoutError as err:
                raise _Refused(HTTPStatus.REQUEST_TIMEOUT, {"error": str(err)}, close=True) from err
            if len(raw) < int(length):
                raise _Refused(HTTPStatus.BAD_REQUEST, {"error": "the body ended early"}, close=True)
            return raw

        def _verified(self, user: str | None) -> str | None:
            """``user`` if the request proves it with that user's token; None for a request without a user."""
            if not user:
                return None
            if len(user) > MAX_USER_LENGTH:
                raise ValueError(f"a user name has at most {MAX_USER_LENGTH} characters")
            scheme, _, token = self.headers.get("Authorization", "").partition(" ")
            if scheme.lower() != "bearer" or not tokens.valid(user, token.strip()):
                raise _Refused(HTTPStatus.UNAUTHORIZED, {"error": "a user needs that user's token"},
                               {"WWW-Authenticate": "Bearer"})
            return user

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
            if scaled:
                user = self._verified(params.get("user", [""])[0])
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
                logged = service.record(q, self._verified(user)) if scaled else service.record(q)
                if logged is None:
                    raise ValueError("the query is empty after normalisation")
                return "/queries", HTTPStatus.ACCEPTED, {"logged": logged}, {}
            if method == "POST" and path == "/rebuild":
                try:
                    return "/rebuild", HTTPStatus.OK, service.rebuild(), {}
                except DeployRejected as err:
                    raise _Refused(HTTPStatus.CONFLICT, {"error": "rebuild rejected", "version": err.version,
                                                         "problems": err.problems}) from err
            if scaled and method == "POST" and path == "/rollback":
                try:
                    return "/rollback", HTTPStatus.OK, service.rollback(), {}
                except RuntimeError as err:
                    raise _Refused(HTTPStatus.CONFLICT, {"error": str(err)}) from err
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
            path = "/"
            route, headers = "unknown", {}
            self._unread = False
            try:
                try:
                    url = urlsplit(self.path)
                except ValueError as err:  # such as http://[/suggest
                    raise _Refused(HTTPStatus.BAD_REQUEST, {"error": "bad request target"}, close=True) from err
                path = url.path.rstrip("/") or "/"
                self._raw = self._read_body()
                route, status, body, headers = self._route(method, path, url.query)
            except _Refused as err:
                status, body, headers = err.status, err.body, err.headers
                if err.close:
                    self.close_connection = self._unread = True
            except RecursionError:
                status, body = HTTPStatus.BAD_REQUEST, {"error": "the JSON is nested too deeply"}
            except ValueError as err:  # also bad JSON and bad k
                status, body = HTTPStatus.BAD_REQUEST, {"error": str(err)}
            except ConnectionError:
                raise
            except Exception:
                LOGGER.exception("request %s failed", request_id)
                status, body = HTTPStatus.INTERNAL_SERVER_ERROR, {"error": "internal error"}
            if self.close_connection:
                headers = {**headers, "Connection": "close"}
            if route == "unknown" and path in _KNOWN:
                route = path  # an error before dispatch finished: label by path (a fixed set, no user data)
            if isinstance(body, str):
                self._respond(status, body.encode(), "text/plain; version=0.0.4; charset=utf-8", route, started,
                              request_id, headers, origin=False)
            else:
                self._respond(status, json.dumps(body, sort_keys=True).encode(), "application/json", route,
                              started, request_id, headers,
                              origin=route == "/suggest" and body.get("cache") != "hit")

        def do_GET(self) -> None:  # noqa: N802 - name fixed by http.server
            self._handle("GET")

        def do_POST(self) -> None:  # noqa: N802
            self._handle("POST")

        def log_message(self, format: str, *args: Any) -> None:  # noqa: A002
            """Silence the default access log: the structured line above replaces it."""

    return Handler


def make_server(service, host: str = "127.0.0.1", port: int = 0, tokens: UserTokens | None = None,
                request_timeout_s: float = REQUEST_TIMEOUT_S) -> ThreadingHTTPServer:
    """Create (not start) a server; ``port=0`` picks a free port.

    ``tokens`` checks the users of the scaled service. Without it the server
    makes up a secret of its own, so no user can be proven and only requests
    without a ``user`` are served.
    """
    handler = _make_handler(service, tokens or UserTokens.random(), request_timeout_s)
    server = ThreadingHTTPServer((host, port), handler)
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
    service = ScaledAutocomplete(ShiftedClock(DAY0_MS + 7 * DAY_MS - 6 * 3_600_000), shards=4, replicas_per_shard=2)
    service.ingest(query_log())
    service.rebuild()
    return service


if __name__ == "__main__":  # pragma: no cover - manual demo
    logging.basicConfig(level=logging.INFO, format="%(message)s")
    user_tokens = UserTokens.from_env()
    if user_tokens is None:  # no usable secret: one that is good for this run, and a token to try it with
        user_tokens = UserTokens.random()
        print(f"token of the demo user ana (this run only): {user_tokens.issue('ana')}")
    srv = make_server(demo_service(), port=DEFAULT_PORT, tokens=user_tokens)
    print(f"serving on http://127.0.0.1:{DEFAULT_PORT} (try /suggest?q=wea, /suggest?q=amzon, /metrics)  "
          "(Ctrl-C to stop)", flush=True)
    srv.serve_forever()
