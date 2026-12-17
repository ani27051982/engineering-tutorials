"""HTTP front end for :class:`~newsfeed.service.NewsFeedService`.

Routes (JSON in and out, except ``/metrics``):

* ``POST /posts``                       body ``{"author", "text"}`` -> 201 the post
* ``DELETE /posts/<id>?author=<user>``  -> ``{"deleted": id}`` (403 if ``author`` is not the author)
* ``PUT /follows/<follower>/<followee>`` -> ``{"followed": bool}``
* ``DELETE /follows/<follower>/<followee>`` -> ``{"unfollowed": bool}``
* ``POST /likes``                       body ``{"user", "post_id"}`` -> ``{"interactions": n}``
* ``POST /sessions/<user>``             the app opened: warm the timeline -> ``{"warmed": bool}``
* ``GET /feed/<user>?limit=20&cursor=...&hide_seen=1`` -> ``{"items", "next_cursor", "as_of", "ranking"}``
* ``GET /stats``                        -> post/user counts and the fan-out work counters
* ``GET /metrics``                      -> Prometheus text format (version 0.0.4)

Errors are JSON too: 400 for bad input (including a malformed cursor), 403
for deleting someone else's post, 404 for an unknown route or post.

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
from urllib.parse import parse_qs, unquote, urlsplit

from newsfeed.metrics import log_event
from newsfeed.service import NewsFeedService, scaled_fanout

#: Port used by ``make run`` and ``make run-all`` (assigned to this lesson).
DEFAULT_PORT = 18014

LOGGER = logging.getLogger("newsfeed.http")

_REQUEST_ID = re.compile(r"^[A-Za-z0-9._-]{1,64}$")


def _make_handler(service: NewsFeedService) -> type[BaseHTTPRequestHandler]:
    """Build a handler class bound to ``service`` (http.server wants a class)."""
    ids = itertools.count(1)

    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"
        # Headers and body go out in two writes; with Nagle's algorithm on, the
        # body then waits for the client's delayed ACK (about 40 ms on Linux)
        # on every keep-alive request. TCP_NODELAY removes that stall.
        disable_nagle_algorithm = True

        def _respond(self, status: HTTPStatus, payload: bytes, content_type: str, route: str,
                     started: float, request_id: str) -> None:
            # Count before sending: once a client holds its response, the
            # request is already in /metrics (counting after the write let a
            # fast client scrape /metrics before the count landed).
            duration = time.perf_counter() - started
            service.m_requests.inc(method=self.command, route=route, status=str(int(status)))
            service.m_latency.observe(duration)
            log_event(LOGGER, "http_request", request_id, method=self.command, route=route, path=self.path,
                      status=int(status), duration_ms=round(duration * 1000, 3))
            self.send_response(status)
            self.send_header("Content-Type", content_type)
            self.send_header("Content-Length", str(len(payload)))
            self.send_header("X-Request-ID", request_id)
            self.end_headers()
            self.wfile.write(payload)

        def _parts(self) -> tuple[list[str], dict[str, list[str]]]:
            url = urlsplit(self.path)
            return [unquote(p) for p in url.path.strip("/").split("/")], parse_qs(url.query)

        def _body(self) -> dict:
            body = json.loads(self.rfile.read(int(self.headers.get("Content-Length", "0"))) or b"{}")
            if not isinstance(body, dict):
                raise ValueError("expected a JSON object")
            return body

        def _route(self, method: str, parts: list[str], query: dict[str, list[str]]) -> tuple[str, HTTPStatus, Any]:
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
                body = self._body()
                return "/posts", HTTPStatus.CREATED, service.publish(body.get("author"), body.get("text")).as_dict()
            if method == "DELETE" and len(parts) == 2 and parts[0] == "posts":
                post = service.delete_post(int(parts[1]), query.get("author", [None])[0])
                return "/posts/{id}", HTTPStatus.OK, {"deleted": post.post_id}
            if method == "POST" and parts == ["likes"]:
                body = self._body()
                count = service.like(body.get("user"), int(body.get("post_id")))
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
            given = self.headers.get("X-Request-ID", "")
            # Accept the caller's id only if it is short and plain, so it can be logged safely.
            request_id = given if _REQUEST_ID.match(given) else f"req-{next(ids):06d}"
            parts, query = self._parts()
            route = "unknown"
            try:
                route, status, body = self._route(method, parts, query)
            except KeyError as err:
                status, body = HTTPStatus.NOT_FOUND, {"error": f"no such post {err.args[0]}"}
            except PermissionError as err:
                status, body = HTTPStatus.FORBIDDEN, {"error": str(err)}
            except (ValueError, TypeError) as err:
                status, body = HTTPStatus.BAD_REQUEST, {"error": str(err)}
            if route == "unknown" and parts and parts[0] in ("feed", "posts", "likes", "follows", "sessions"):
                route = f"/{parts[0]}"  # an error before dispatch finished: label by resource
            if isinstance(body, str):
                self._respond(status, body.encode(), "text/plain; version=0.0.4; charset=utf-8", route,
                              started, request_id)
            else:
                self._respond(status, json.dumps(body, sort_keys=True).encode(), "application/json", route,
                              started, request_id)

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


def make_server(service: NewsFeedService, host: str = "127.0.0.1", port: int = 0) -> ThreadingHTTPServer:
    """Create (not start) a server; ``port=0`` picks a free port."""
    server = ThreadingHTTPServer((host, port), _make_handler(service))
    server.daemon_threads = True
    return server


def serve_in_background(server: ThreadingHTTPServer, poll_interval: float = 0.05) -> threading.Thread:
    """Run ``serve_forever`` on a daemon thread; a short poll keeps shutdown fast."""
    thread = threading.Thread(target=server.serve_forever, kwargs={"poll_interval": poll_interval}, daemon=True)
    thread.start()
    return thread


def demo_service() -> NewsFeedService:
    """What ``make run`` serves: the scaled fan-out, threshold 3, workers on a background thread."""
    service = NewsFeedService(
        fanout_factory=scaled_fanout(celebrity_threshold=3, shards=4, partitions=8, batch_size=100),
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
