"""HTTP front end for :class:`~photofeed.service.PhotoService` (JSON in and out).

Ids are 64-bit and sent as **strings** (a JavaScript number holds only 53
bits). In production the acting user comes from the session token; here it
is a field (``user_id``, ``viewer_id``) so the lesson needs no auth service.

Routes (``{id}`` is a path parameter):

* ``POST /users`` ``{"username", "private"?}`` -> 201; ``POST /users/{id}/privacy`` ``{"private"}``
  (true or false)
* ``POST /follows`` ``{"follower_id", "followee_id"}`` -> 200 ``following`` or ``requested``;
  ``DELETE /follows?follower_id=&followee_id=``; ``POST /follows/approve`` ``{"owner_id", "requester_id"}``
* ``POST /blocks`` ``{"blocker_id", "blocked_id"}``
* ``POST /uploads`` ``{"user_id", "size_bytes"}`` -> 201 a pre-signed ``PUT`` URL;
  ``PUT /uploads/{id}?expires=&max=&sig=`` raw bytes (the object store) -> 200, 403 bad or expired
  signature, 409 already used by a post or story, 413 too large
* ``POST /posts`` ``{"user_id", "upload_id", "caption"}`` with ``Idempotency-Key`` -> 202
  ``processing`` (200 with the first post for a retry, 422 for a key used with another upload or
  caption, 410 if the first post was deleted); ``GET /posts/{id}?viewer_id=``;
  ``DELETE /posts/{id}?user_id=``
* ``POST /posts/{id}/likes`` ``{"user_id", "seq"?}``, ``DELETE /posts/{id}/likes?user_id=&seq=``;
  ``POST /posts/{id}/comments`` ``{"user_id", "text"}``, ``GET /posts/{id}/comments?viewer_id=``
* ``GET /feed?viewer_id=&limit=&cursor=`` -> a page and ``next_cursor`` (410 when the cursor's
  session expired); ``GET /feed/new?viewer_id=&since=<watermark>``
* ``POST /stories`` ``{"user_id", "upload_id"}``, ``GET /stories?viewer_id=``
* ``GET /media/{hash}/{variant}?expires=&sig=`` -> the bytes through a CDN edge, ``X-Cache: HIT|MISS``
* ``POST /admin/process`` (drain the queues), ``/admin/aggregate``, ``/admin/reconcile``,
  ``/admin/rebalance`` ``{"add_node"?}``; ``GET /health``; ``GET /metrics`` (Prometheus text 0.0.4)

Every response carries ``X-Request-ID`` (the caller's if short and plain,
otherwise a new ``req-000001``) and every request writes one JSON log line.

An answer that is sent before the whole body was read closes the connection,
so the rest of the body is never taken for the next request. That includes a
request with a malformed header line, which can hide the length of a body.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import itertools
import json
import logging
import re
import secrets
import socket
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any
from urllib.parse import parse_qs, urlsplit

from photofeed.clock import SystemClock
from photofeed.metrics import log_event
from photofeed.service import ApiError, Config, PhotoService

#: Port used by ``make run`` and ``make run-all`` (assigned to this lesson).
DEFAULT_PORT = 18146

#: Largest JSON body. For ``PUT /uploads/{id}`` the limit is ``Config.max_upload_bytes``.
MAX_JSON_BODY = 1_000_000

#: A connection that sends nothing for this long, in the middle of a request or between two, is closed.
SOCKET_TIMEOUT_S = 10

#: After a refusal, read this much of the unread body for at most this long, so the client gets to the answer.
LINGER_BYTES, LINGER_S = 16_000_000, 3.0

LOGGER = logging.getLogger("photofeed.http")

_REQUEST_ID = re.compile(r"[A-Za-z0-9._-]{1,64}")
_DIGITS = re.compile(r"[0-9]{1,20}")
_INTEGER = re.compile(r"-?[0-9]{1,20}")

#: What http.server refuses before a route is known, as error codes of this API.
_PROTOCOL_ERRORS = {414: "uri_too_long", 431: "headers_too_large", 501: "unknown_method", 505: "bad_http_version"}

#: (method, regex, route template); the template labels metrics so ids never become label values.
ROUTES: list[tuple[str, re.Pattern, str]] = [(m, re.compile(f"^{p}$"), t) for m, p, t in [
    ("GET", r"/health", "/health"),
    ("GET", r"/metrics", "/metrics"),
    ("POST", r"/users", "/users"),
    ("POST", r"/users/([0-9]{1,20})/privacy", "/users/{id}/privacy"),
    ("POST", r"/follows", "/follows"),
    ("DELETE", r"/follows", "/follows"),
    ("POST", r"/follows/approve", "/follows/approve"),
    ("POST", r"/blocks", "/blocks"),
    ("POST", r"/uploads", "/uploads"),
    ("PUT", r"/uploads/([A-Za-z0-9]+)", "/uploads/{id}"),
    ("POST", r"/posts", "/posts"),
    ("GET", r"/posts/([0-9]{1,20})", "/posts/{id}"),
    ("DELETE", r"/posts/([0-9]{1,20})", "/posts/{id}"),
    ("POST", r"/posts/([0-9]{1,20})/likes", "/posts/{id}/likes"),
    ("DELETE", r"/posts/([0-9]{1,20})/likes", "/posts/{id}/likes"),
    ("POST", r"/posts/([0-9]{1,20})/comments", "/posts/{id}/comments"),
    ("GET", r"/posts/([0-9]{1,20})/comments", "/posts/{id}/comments"),
    ("GET", r"/feed", "/feed"),
    ("GET", r"/feed/new", "/feed/new"),
    ("POST", r"/stories", "/stories"),
    ("GET", r"/stories", "/stories"),
    ("GET", r"/media/([0-9a-f]{64})/(thumb|feed|full)", "/media/{hash}/{variant}"),
    ("POST", r"/admin/process", "/admin/process"),
    ("POST", r"/admin/aggregate", "/admin/aggregate"),
    ("POST", r"/admin/reconcile", "/admin/reconcile"),
    ("POST", r"/admin/rebalance", "/admin/rebalance"),
]]


def _dump(payload: Any) -> bytes:
    return json.dumps(payload, sort_keys=True, separators=(",", ":")).encode()


def _id(value: Any, name: str) -> int:
    """Parse an id sent as a string (or an int); 400 otherwise."""
    if isinstance(value, bool):
        raise ApiError(400, "bad_id", f"{name} must be an id")
    if isinstance(value, int) and value > 0:
        return value
    if isinstance(value, str) and _DIGITS.fullmatch(value):
        return int(value)
    raise ApiError(400, "bad_id", f"{name} must be an id (a string of digits)")


def _flag(data: dict, name: str, default: bool | None = None) -> bool:
    """A JSON true or false; 400 for anything else, or for none if there is no default."""
    value = data.get(name, default)
    if not isinstance(value, bool):
        raise ApiError(400, f"bad_{name}", f"{name} must be true or false")
    return value


def _one(query: dict, name: str, default: str | None = None) -> str | None:
    values = query.get(name)
    return values[0] if values else default


def _int(query: dict, name: str, default: int | None = None, lo: int = 0, hi: int = 2 ** 63) -> int:
    raw = _one(query, name)
    if raw is None:
        if default is None:
            raise ApiError(400, "missing_parameter", f"{name} is required")
        return default
    if not _INTEGER.fullmatch(raw) or not lo <= int(raw) <= hi:
        raise ApiError(400, "bad_parameter", f"{name} must be an integer in [{lo}, {hi}]")
    return int(raw)


def _make_handler(service: PhotoService) -> type[BaseHTTPRequestHandler]:
    """Build a handler class bound to ``service`` (http.server wants a class)."""
    ids = itertools.count(1)
    id_lock = threading.Lock()

    def body(raw: bytes) -> dict:
        try:
            data = json.loads(raw or b"{}")
            json.dumps(data, ensure_ascii=False).encode()  # refuses half of a surrogate pair: it is not text
        except (ValueError, RecursionError):
            raise ApiError(400, "bad_json", "body must be JSON") from None
        if not isinstance(data, dict):
            raise ApiError(400, "bad_json", "body must be a JSON object")
        return data

    def dispatch(method: str, route: str, args: tuple, query: dict, raw: bytes, headers,
                 rid: str) -> tuple[int, Any, dict, dict]:
        """Returns ``(status, payload, extra headers, log fields)``; payload bytes are sent as is."""
        s = service
        if route == "/health":
            return 200, {"status": "ok"}, {}, {}
        if route == "/metrics":
            return 200, s.registry.expose().encode(), {"Content-Type": "text/plain; version=0.0.4; charset=utf-8"}, {}
        if route == "/users":
            d = body(raw)
            u = s.create_user(d.get("username"), _flag(d, "private", False), rid)
            return 201, u.view(), {}, {"user_id": u.user_id}
        if route == "/users/{id}/privacy":
            return 200, s.set_private(_id(args[0], "id"), _flag(body(raw), "private")), {}, {}
        if route == "/follows" and method == "POST":
            d = body(raw)
            return 200, s.follow(_id(d.get("follower_id"), "follower_id"), _id(d.get("followee_id"), "followee_id"),
                                 rid), {}, {}
        if route == "/follows":
            return 200, s.unfollow(_id(_one(query, "follower_id"), "follower_id"),
                                   _id(_one(query, "followee_id"), "followee_id")), {}, {}
        if route == "/follows/approve":
            d = body(raw)
            return 200, s.approve(_id(d.get("owner_id"), "owner_id"), _id(d.get("requester_id"), "requester_id"),
                                  rid), {}, {}
        if route == "/blocks":
            d = body(raw)
            return 200, s.block(_id(d.get("blocker_id"), "blocker_id"), _id(d.get("blocked_id"), "blocked_id"),
                                rid), {}, {}
        if route == "/uploads":
            d = body(raw)
            return 201, s.request_upload(_id(d.get("user_id"), "user_id"), d.get("size_bytes"), rid), {}, {}
        if route == "/uploads/{id}":
            out = s.put_blob(f"/uploads/{args[0]}", _int(query, "expires"), _int(query, "max"),
                             _one(query, "sig", ""), raw, rid)
            return 200, out, {}, {"bytes": len(raw)}
        if route == "/posts":
            d = body(raw)
            key = headers.get("Idempotency-Key") or None
            view, created = s.create_post(_id(d.get("user_id"), "user_id"), str(d.get("upload_id", "")),
                                          d.get("caption", ""), key, rid)
            return (202 if created else 200), view, {}, {"post_id": view["post_id"], "created": created}
        if route == "/posts/{id}" and method == "GET":
            return 200, s.get_post(_id(_one(query, "viewer_id"), "viewer_id"), int(args[0])), {}, {}
        if route == "/posts/{id}":
            return 200, s.delete_post(_id(_one(query, "user_id"), "user_id"), int(args[0]), rid), {}, {}
        if route == "/posts/{id}/likes":
            if method == "POST":
                d = body(raw)
                user, seq, liked = d.get("user_id"), d.get("seq"), True
            else:
                user, seq, liked = _one(query, "user_id"), _one(query, "seq"), False
            if seq is not None and (isinstance(seq, bool) or not _DIGITS.fullmatch(str(seq))):
                raise ApiError(400, "bad_seq", "seq must be a non-negative integer")
            out = s.like(_id(user, "user_id"), int(args[0]), liked, None if seq is None else int(seq), rid)
            return 200, out, {}, {"like_result": out["result"]}
        if route == "/posts/{id}/comments" and method == "POST":
            d = body(raw)
            return 201, s.comment(_id(d.get("user_id"), "user_id"), int(args[0]), d.get("text"), rid), {}, {}
        if route == "/posts/{id}/comments":
            return 200, {"comments": s.comments(_id(_one(query, "viewer_id"), "viewer_id"), int(args[0]))}, {}, {}
        if route == "/feed":
            viewer = _id(_one(query, "viewer_id"), "viewer_id")
            page, st = s.read_feed(viewer, _int(query, "limit", 10, 1, 50), _one(query, "cursor"), rid)
            return 200, page, {}, {"viewer": viewer, "returned": st.returned, "filtered": st.filtered,
                                   "pulled": st.timelines_pulled, "cache_hit": st.cache_hit}
        if route == "/feed/new":
            return 200, s.new_posts(_id(_one(query, "viewer_id"), "viewer_id"), _int(query, "since", 0)), {}, {}
        if route == "/stories" and method == "POST":
            d = body(raw)
            return 201, s.add_story(_id(d.get("user_id"), "user_id"), str(d.get("upload_id", "")), rid), {}, {}
        if route == "/stories":
            return 200, {"stories": s.stories_for(_id(_one(query, "viewer_id"), "viewer_id"))}, {}, {}
        if route == "/media/{hash}/{variant}":
            client = headers.get("X-Client", "anon")[:64]
            status, data, cache = s.media_get(f"/media/{args[0]}/{args[1]}", _int(query, "expires"),
                                              _one(query, "sig", ""), client)
            if status != 200:
                return status, {"error": "denied" if status == 403 else "not_found"}, {"X-Cache": cache}, {}
            return 200, data, {"Content-Type": "application/octet-stream", "X-Cache": cache,
                               "Cache-Control": "public, max-age=31536000, immutable"}, {"cache": cache}
        if route == "/admin/process":
            return 200, {"jobs": s.process_pending(rid=rid), "relayed": s.relay_follows()}, {}, {}
        if route == "/admin/aggregate":
            return 200, s.aggregate_counters(), {}, {}
        if route == "/admin/reconcile":
            return 200, s.reconcile_counters(), {}, {}
        if route == "/admin/rebalance":
            out = s.rebalance(body(raw).get("add_node"))
            return 200, {k: v for k, v in out.items() if k != "moves"} | {"moves": out["moves"][:50]}, {}, {}
        raise ApiError(404, "unknown_route")  # every template is handled above

    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"
        # Headers and body go out in two writes; with Nagle's algorithm on, the
        # body then waits for the client's delayed ACK (about 40 ms on Linux)
        # on every keep-alive request. TCP_NODELAY removes that stall.
        disable_nagle_algorithm = True
        # Without a timeout a client that sends half a request and stops keeps its thread for ever.
        timeout = SOCKET_TIMEOUT_S

        def _send(self, status: int, payload: Any, method: str, route: str, started: float, rid: str, headers: dict,
                  fields: dict) -> None:
            data = payload if isinstance(payload, bytes) else _dump(payload)
            # Count before sending: once a client holds its response, the request is already in /metrics.
            duration = time.perf_counter() - started
            service.m_requests.inc(method=method, route=route, status=str(status))
            service.m_http_latency.observe(duration, route=route)
            log_event(LOGGER, "http_request", rid, method=method, route=route, status=status,
                      duration_ms=round(duration * 1000, 3), **fields)
            try:
                self.send_response(status)
                self.send_header("Content-Type", headers.pop("Content-Type", "application/json"))
                for k, v in headers.items():
                    self.send_header(k, v)
                self.send_header("Content-Length", str(len(data)))
                self.send_header("X-Request-ID", rid)
                if self.close_connection:
                    self.send_header("Connection", "close")
                self.end_headers()
                if method != "HEAD":  # HEAD: the headers of a GET without its body
                    self.wfile.write(data)
            except OSError:  # the client hung up: nobody is left to answer
                self.close_connection = True

        def _refuse(self, status: int, code: str, message: str, method: str, route: str, started: float,
                    rid: str) -> None:
            """Answer before the body was read (to its end) and close: the rest must not become the next request."""
            self.close_connection = True
            self._send(status, {"error": code, "message": message}, method, route, started, rid, {}, {})
            # Closing with unread bytes resets the connection, and the client may lose the answer. Read on for a bit.
            left, until = LINGER_BYTES, time.monotonic() + LINGER_S
            try:
                self.connection.shutdown(socket.SHUT_WR)  # the client sees the end of the answer at once
                self.connection.settimeout(1)
                while left > 0 and time.monotonic() < until:
                    got = len(self.rfile.read1(65_536))
                    if not got:
                        break
                    left -= got
            except (OSError, ValueError):
                pass

        def parse_request(self) -> bool:
            self.headers = None  # those of the previous request on this connection say nothing about this one
            ok = super().parse_request()
            if ok and self.request_version == "HTTP/0.9":  # "GET /path" alone: no headers, no status line back
                self.send_error(400, "the request line has no HTTP version")
                return False
            return ok

        def _request_id(self) -> str:
            headers = getattr(self, "headers", None)
            given = headers.get("X-Request-ID", "") if headers else ""
            if _REQUEST_ID.fullmatch(given):
                return given
            with id_lock:
                return f"req-{next(ids):06d}"

        def _body(self, method: str, limit: int) -> tuple[bytes, tuple[int, str, str] | None]:
            """The request body, or the refusal ``(status, code, message)`` when it cannot be read safely."""
            if self.headers.defects or self.headers.get_payload():
                # A line without a colon, "Content-Length : 5" or a bare carriage return can end the headers early
                # for the parser: the length after it is lost, and the body would be taken for the next request.
                return b"", (400, "bad_headers", "a header line is malformed")
            if self.headers.get("Transfer-Encoding") is not None:
                return b"", (411, "length_required", "send a Content-Length; chunked bodies are not supported")
            lengths = set(self.headers.get_all("Content-Length") or ())
            if not lengths:
                if method == "PUT":  # an upload without a length: do not store it as an empty photo
                    return b"", (411, "length_required", "send a Content-Length")
                return b"", None
            length = lengths.pop().strip()
            if lengths or not _DIGITS.fullmatch(length):
                return b"", (400, "bad_content_length", "Content-Length must be one number")
            if int(length) > limit:
                return b"", (413, "body_too_large", f"at most {limit} bytes")
            try:
                raw = self.rfile.read(int(length))
            except TimeoutError:
                return b"", (408, "request_timeout", "the body did not arrive in time")
            except OSError:
                raw = b""
            if len(raw) < int(length):  # the connection broke: half a photo is not an upload
                return b"", (400, "incomplete_body", "the connection ended before the body did")
            return raw, None

        def _handle(self, method: str) -> None:
            started = time.perf_counter()
            rid = self._request_id()
            try:
                url = urlsplit(self.path)
            except ValueError:  # a target such as http://[
                self._refuse(400, "bad_target", "the request target is not a URL", method, "unknown", started, rid)
                return
            route, args, known = "unknown", (), None
            lookup = "GET" if method == "HEAD" else method
            for m, rx, template in ROUTES:
                match = rx.match(url.path)
                if match:
                    known = known or template
                    if m == lookup:
                        route, args = template, match.groups()
                        break
            label = known if route == "unknown" and known else route
            upload = route == "/uploads/{id}"
            raw, refused = self._body(method, service.cfg.max_upload_bytes if upload else MAX_JSON_BODY)
            if refused:
                if upload and refused[0] == 413:
                    service.m_uploads.inc(result="too_large")
                self._refuse(*refused, method, label, started, rid)
                return
            if route == "unknown":  # unknown paths are labelled "unknown", never with the raw path
                self._send(405 if known else 404, {"error": "method_not_allowed" if known else "unknown_route"},
                           method, label, started, rid, {}, {})
                return
            try:
                status, payload, headers, fields = dispatch(lookup, route, args, parse_qs(url.query), raw,
                                                            self.headers, rid)
            except ApiError as e:
                status, payload, headers, fields = e.status, {"error": e.code, "message": e.message}, {}, {}
            except Exception as e:  # noqa: BLE001 - a bug must answer 500 and keep the server up
                LOGGER.exception("unhandled error")
                status, payload, headers, fields = 500, {"error": "internal"}, {}, {"exception": type(e).__name__}
            self._send(status, payload, method, route, started, rid, headers, fields)

        def send_error(self, code: int, message: str | None = None, explain: str | None = None) -> None:
            """What http.server refuses itself (a broken request line, an unknown verb), in this API's error shape."""
            self.request_version = self.protocol_version  # it assumes HTTP/0.9, which has no status line or headers
            self._refuse(int(code), _PROTOCOL_ERRORS.get(int(code), "bad_request"), message or "", "other", "unknown",
                         time.perf_counter(), self._request_id())

        def do_GET(self) -> None:  # noqa: N802 - name fixed by http.server
            self._handle("GET")

        def do_HEAD(self) -> None:  # noqa: N802
            self._handle("HEAD")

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

        def log_message(self, format: str, *args: Any) -> None:  # noqa: A002
            """Silence the default access log: the structured line above replaces it."""

    return Handler


def make_server(service: PhotoService, host: str = "127.0.0.1", port: int = 0) -> ThreadingHTTPServer:
    """Create (not start) a server; ``port=0`` picks a free port."""
    server = ThreadingHTTPServer((host, port), _make_handler(service))
    server.daemon_threads = True
    return server


def serve_in_background(server: ThreadingHTTPServer, poll_interval: float = 0.05) -> threading.Thread:
    """Run ``serve_forever`` on a daemon thread; a short poll keeps shutdown fast."""
    thread = threading.Thread(target=server.serve_forever, kwargs={"poll_interval": poll_interval}, daemon=True)
    thread.start()
    return thread


def start_workers(service: PhotoService, interval_s: float = 0.05) -> threading.Event:
    """Background workers (media, fan-out, relay, counter aggregation, story sweeper); set the event to stop."""
    stop = threading.Event()

    def loop() -> None:
        while not stop.wait(interval_s):
            try:
                service.tick()
            except Exception:  # noqa: BLE001 - this thread does all the background work: log and go on
                LOGGER.exception("background work failed")

    threading.Thread(target=loop, daemon=True).start()
    return stop


def demo_service() -> PhotoService:
    """What ``make run`` serves: the defaults (celebrity threshold 1,000 followers, 256 logical shards).

    The signing secret is new on every start: the one in ``Config`` is in a
    public repository, so with it anybody could sign upload and media URLs.
    """
    return PhotoService(SystemClock(), Config(secret=secrets.token_bytes(32)))


if __name__ == "__main__":  # pragma: no cover - manual demo
    logging.basicConfig(level=logging.INFO, format="%(message)s")
    svc = demo_service()
    start_workers(svc)
    srv = make_server(svc, port=DEFAULT_PORT)
    print(f"serving on http://127.0.0.1:{DEFAULT_PORT}: POST /users, /follows, /uploads, PUT /uploads/<id>, "
          "POST /posts, GET /feed, /posts/<id>, /media/..., /stories, /health, /metrics  (Ctrl-C to stop)",
          flush=True)
    srv.serve_forever()
