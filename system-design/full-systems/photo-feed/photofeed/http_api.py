"""HTTP front end for :class:`~photofeed.service.PhotoService` (JSON in and out).

Ids are 64-bit and sent as **strings** (a JavaScript number holds only 53
bits). In production the acting user comes from the session token; here it
is a field (``user_id``, ``viewer_id``) so the lesson needs no auth service.

Routes (``{id}`` is a path parameter):

* ``POST /users`` ``{"username", "private"?}`` -> 201; ``POST /users/{id}/privacy`` ``{"private"}``
* ``POST /follows`` ``{"follower_id", "followee_id"}`` -> 200 ``following`` or ``requested``;
  ``DELETE /follows?follower_id=&followee_id=``; ``POST /follows/approve`` ``{"owner_id", "requester_id"}``
* ``POST /blocks`` ``{"blocker_id", "blocked_id"}``
* ``POST /uploads`` ``{"user_id", "size_bytes"}`` -> 201 a pre-signed ``PUT`` URL;
  ``PUT /uploads/{id}?expires=&max=&sig=`` raw bytes (the object store) -> 200, 403 bad or expired
  signature, 413 too large
* ``POST /posts`` ``{"user_id", "upload_id", "caption"}`` with ``Idempotency-Key`` -> 202
  ``processing`` (200 with the first post for a retry); ``GET /posts/{id}?viewer_id=``;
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
from urllib.parse import parse_qs, urlsplit

from photofeed.clock import SystemClock
from photofeed.metrics import log_event
from photofeed.service import ApiError, Config, PhotoService

#: Port used by ``make run`` and ``make run-all`` (assigned to this lesson).
DEFAULT_PORT = 18146

#: Largest request body accepted by this lesson server (uploads included).
MAX_BODY = 12_000_000

LOGGER = logging.getLogger("photofeed.http")

_REQUEST_ID = re.compile(r"^[A-Za-z0-9._-]{1,64}$")

#: (method, regex, route template); the template labels metrics so ids never become label values.
ROUTES: list[tuple[str, re.Pattern, str]] = [(m, re.compile(f"^{p}$"), t) for m, p, t in [
    ("GET", r"/health", "/health"),
    ("GET", r"/metrics", "/metrics"),
    ("POST", r"/users", "/users"),
    ("POST", r"/users/(\d+)/privacy", "/users/{id}/privacy"),
    ("POST", r"/follows", "/follows"),
    ("DELETE", r"/follows", "/follows"),
    ("POST", r"/follows/approve", "/follows/approve"),
    ("POST", r"/blocks", "/blocks"),
    ("POST", r"/uploads", "/uploads"),
    ("PUT", r"/uploads/([A-Za-z0-9]+)", "/uploads/{id}"),
    ("POST", r"/posts", "/posts"),
    ("GET", r"/posts/(\d+)", "/posts/{id}"),
    ("DELETE", r"/posts/(\d+)", "/posts/{id}"),
    ("POST", r"/posts/(\d+)/likes", "/posts/{id}/likes"),
    ("DELETE", r"/posts/(\d+)/likes", "/posts/{id}/likes"),
    ("POST", r"/posts/(\d+)/comments", "/posts/{id}/comments"),
    ("GET", r"/posts/(\d+)/comments", "/posts/{id}/comments"),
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
    if isinstance(value, str) and value.isdigit() and 0 < len(value) <= 20:
        return int(value)
    raise ApiError(400, "bad_id", f"{name} must be an id (a string of digits)")


def _one(query: dict, name: str, default: str | None = None) -> str | None:
    values = query.get(name)
    return values[0] if values else default


def _int(query: dict, name: str, default: int | None = None, lo: int = 0, hi: int = 2 ** 63) -> int:
    raw = _one(query, name)
    if raw is None:
        if default is None:
            raise ApiError(400, "missing_parameter", f"{name} is required")
        return default
    if not raw.lstrip("-").isdigit() or not lo <= int(raw) <= hi:
        raise ApiError(400, "bad_parameter", f"{name} must be an integer in [{lo}, {hi}]")
    return int(raw)


def _make_handler(service: PhotoService) -> type[BaseHTTPRequestHandler]:
    """Build a handler class bound to ``service`` (http.server wants a class)."""
    ids = itertools.count(1)
    id_lock = threading.Lock()

    def body(raw: bytes) -> dict:
        try:
            data = json.loads(raw or b"{}")
        except (ValueError, UnicodeDecodeError):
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
            u = s.create_user(d.get("username"), bool(d.get("private", False)), rid)
            return 201, u.view(), {}, {"user_id": u.user_id}
        if route == "/users/{id}/privacy":
            return 200, s.set_private(_id(args[0], "id"), bool(body(raw).get("private"))), {}, {}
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
            if seq is not None and (isinstance(seq, bool) or not str(seq).isdigit()):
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
            d = body(raw)
            out = s.rebalance(d.get("add_node") or None)
            return 200, {k: v for k, v in out.items() if k != "moves"} | {"moves": out["moves"][:50]}, {}, {}
        raise ApiError(404, "unknown_route")  # pragma: no cover - every template is handled above

    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"
        # Headers and body go out in two writes; with Nagle's algorithm on, the
        # body then waits for the client's delayed ACK (about 40 ms on Linux)
        # on every keep-alive request. TCP_NODELAY removes that stall.
        disable_nagle_algorithm = True

        def _send(self, status: int, payload: Any, route: str, started: float, rid: str, headers: dict,
                  fields: dict) -> None:
            data = payload if isinstance(payload, bytes) else _dump(payload)
            # Count before sending: once a client holds its response, the request is already in /metrics.
            duration = time.perf_counter() - started
            service.m_requests.inc(method=self.command, route=route, status=str(status))
            service.m_http_latency.observe(duration, route=route)
            log_event(LOGGER, "http_request", rid, method=self.command, route=route, status=status,
                      duration_ms=round(duration * 1000, 3), **fields)
            self.send_response(status)
            self.send_header("Content-Type", headers.pop("Content-Type", "application/json"))
            for k, v in headers.items():
                self.send_header(k, v)
            self.send_header("Content-Length", str(len(data)))
            self.send_header("X-Request-ID", rid)
            self.end_headers()
            self.wfile.write(data)

        def _handle(self, method: str) -> None:
            started = time.perf_counter()
            given = self.headers.get("X-Request-ID", "")
            if _REQUEST_ID.match(given):
                rid = given
            else:
                with id_lock:
                    rid = f"req-{next(ids):06d}"
            url = urlsplit(self.path)
            try:
                length = int(self.headers.get("Content-Length", "0") or 0)
            except ValueError:
                length = -1
            if length < 0 or length > MAX_BODY:
                self.close_connection = True  # the body was not read, so the connection cannot be reused
                self._send(413 if length > MAX_BODY else 400, {"error": "body too large or bad length"},
                           "unknown", started, rid, {}, {})
                return
            raw = self.rfile.read(length) if length else b""
            route, args, known = "unknown", (), None
            for m, rx, template in ROUTES:
                match = rx.match(url.path)
                if match:
                    known = known or template
                    if m == method:
                        route, args = template, match.groups()
                        break
            if route == "unknown":  # unknown paths are labelled "unknown", never with the raw path
                self._send(405 if known else 404, {"error": "method_not_allowed" if known else "unknown_route"},
                           known or "unknown", started, rid, {}, {})
                return
            try:
                status, payload, headers, fields = dispatch(method, route, args, parse_qs(url.query), raw,
                                                            self.headers, rid)
            except ApiError as e:
                status, payload, headers, fields = e.status, {"error": e.code, "message": e.message}, {}, {}
            except Exception as e:  # noqa: BLE001 - a bug must answer 500 and keep the server up
                LOGGER.exception("unhandled error")
                status, payload, headers, fields = 500, {"error": "internal"}, {}, {"exception": type(e).__name__}
            self._send(status, payload, route, started, rid, headers, fields)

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
            service.tick()

    threading.Thread(target=loop, daemon=True).start()
    return stop


def demo_service() -> PhotoService:
    """What ``make run`` serves: the defaults (celebrity threshold 1,000 followers, 256 logical shards)."""
    return PhotoService(SystemClock(), Config())


if __name__ == "__main__":  # pragma: no cover - manual demo
    logging.basicConfig(level=logging.INFO, format="%(message)s")
    svc = demo_service()
    start_workers(svc)
    srv = make_server(svc, port=DEFAULT_PORT)
    print(f"serving on http://127.0.0.1:{DEFAULT_PORT}: POST /users, /follows, /uploads, PUT /uploads/<id>, "
          "POST /posts, GET /feed, /posts/<id>, /media/..., /stories, /health, /metrics  (Ctrl-C to stop)",
          flush=True)
    srv.serve_forever()
