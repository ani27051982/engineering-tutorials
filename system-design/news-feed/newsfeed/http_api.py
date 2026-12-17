"""HTTP front end for :class:`~newsfeed.service.NewsFeedService`.

Routes (JSON in and out):

* ``POST /posts``                       body ``{"author", "text"}`` -> 201 the post
* ``PUT /follows/<follower>/<followee>`` -> ``{"followed": bool}``
* ``DELETE /follows/<follower>/<followee>`` -> ``{"unfollowed": bool}``
* ``POST /likes``                       body ``{"user", "post_id"}`` -> ``{"interactions": n}``
* ``GET /feed/<user>?limit=20&cursor=...`` -> ``{"items", "next_cursor", "as_of"}``
* ``GET /stats``                        -> post/user counts and the fan-out work counters

Errors are JSON too: 400 for bad input (including a malformed cursor), 404
for an unknown route or post.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import json
import threading
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any
from urllib.parse import parse_qs, unquote, urlsplit

from newsfeed.service import NewsFeedService


def _make_handler(service: NewsFeedService) -> type[BaseHTTPRequestHandler]:
    """Build a handler class bound to ``service`` (http.server wants a class)."""

    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"

        def _send(self, status: HTTPStatus, body: Any) -> None:
            payload = json.dumps(body, sort_keys=True).encode()
            self.send_response(status)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(payload)))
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

        def _handle(self, method: str) -> None:
            parts, query = self._parts()
            try:
                if method == "GET" and parts == ["stats"]:
                    self._send(HTTPStatus.OK, service.stats())
                elif method == "GET" and len(parts) == 2 and parts[0] == "feed":
                    limit = int(query.get("limit", ["20"])[0])
                    page = service.feed(parts[1], limit, query.get("cursor", [None])[0])
                    self._send(HTTPStatus.OK, page.as_dict())
                elif method == "POST" and parts == ["posts"]:
                    body = self._body()
                    post = service.publish(body.get("author"), body.get("text"))
                    self._send(HTTPStatus.CREATED, post.as_dict())
                elif method == "POST" and parts == ["likes"]:
                    body = self._body()
                    count = service.like(body.get("user"), int(body.get("post_id")))
                    self._send(HTTPStatus.OK, {"interactions": count})
                elif method in ("PUT", "DELETE") and len(parts) == 3 and parts[0] == "follows":
                    if method == "PUT":
                        self._send(HTTPStatus.OK, {"followed": service.follow(parts[1], parts[2])})
                    else:
                        self._send(HTTPStatus.OK, {"unfollowed": service.unfollow(parts[1], parts[2])})
                else:
                    self._send(HTTPStatus.NOT_FOUND, {"error": "unknown route"})
            except KeyError as err:
                self._send(HTTPStatus.NOT_FOUND, {"error": f"no such post {err.args[0]}"})
            except (ValueError, TypeError) as err:
                self._send(HTTPStatus.BAD_REQUEST, {"error": str(err)})

        def do_GET(self) -> None:  # noqa: N802 - name fixed by http.server
            self._handle("GET")

        def do_POST(self) -> None:  # noqa: N802
            self._handle("POST")

        def do_PUT(self) -> None:  # noqa: N802
            self._handle("PUT")

        def do_DELETE(self) -> None:  # noqa: N802
            self._handle("DELETE")

        def log_message(self, format: str, *args: Any) -> None:  # noqa: A002
            """Silence per-request logging to keep test output readable."""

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


if __name__ == "__main__":  # pragma: no cover - manual demo
    srv = make_server(NewsFeedService(celebrity_threshold=3), port=8085)
    print("serving on http://127.0.0.1:8085/feed/<user>, /posts, /follows, /likes, /stats  (Ctrl-C to stop)")
    srv.serve_forever()
