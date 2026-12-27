"""HTTP front end: the same shop API over each data model (``?model=sql|document|wide|graph``).

Routes (JSON in and out, except ``/metrics``). ``model`` defaults to ``sql``;
read routes also accept ``model=all`` (run on every model and compare):

* ``GET /users/{user}/orders?limit=5``         order history
* ``GET /products/{product}``                  product page (rating, newest reviews)
* ``GET /categories/{category}/top-sellers?n=5``
* ``GET /products/{product}/also-bought?n=5``
* ``GET /reports/revenue``                      revenue by category and month
* ``POST /orders``  body ``{"user_id", "items": [{"product_id", "qty"}]}``, optional header
  ``Idempotency-Key``: 201 created, 200 when the key was seen before (the first order is
  returned), 422 ``idempotency_key_reused`` (same user, same key, other items), 409
  ``out_of_stock``, 404 ``not_found``, 400 invalid
* ``POST /reviews`` body ``{"user_id", "product_id", "rating"}``: 201
* ``GET /health``, ``GET /metrics`` (Prometheus text format 0.0.4)

Every 200 or 201 of one model carries ``"cost"`` (round trips, items read and
written, ``two_phase_write`` when the writes went through a multi-item
transaction protocol billed at twice the write cost, ``scatter`` for a read with
no partition key, and the modelled latency) and the headers ``X-Model``,
``X-Round-Trips`` and ``X-Items-Read``. Every response carries an
``X-Request-ID`` (the caller's, if short and plain, otherwise ``req-000001``
...) and every request that is answered writes one JSON log line with it.

What a client may send is bounded: a body needs a ``Content-Length`` (411) of at
most 64 KB (413), a request has 10 s to arrive once its first byte is there, and
a connection that stays silent for 10 s is closed. An answer sent without reading the body closes the connection, because the unread
bytes would otherwise be taken for the next request.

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
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any
from urllib.parse import parse_qs, unquote, urlsplit

from sqlnosql.cost import StoreError
from sqlnosql.domain import CATEGORIES
from sqlnosql.metrics import log_event
from sqlnosql.models import MODELS
from sqlnosql.service import ShopService

#: Port used by ``make run`` and ``make run-all`` (assigned to this lesson).
DEFAULT_PORT = 18117

LOGGER = logging.getLogger("sqlnosql.http")

#: Largest request body: an order of 20 lines needs about 1 KB.
MAX_BODY_BYTES = 65_536
#: Seconds a connection may stay silent, and a request may take to arrive.
SOCKET_TIMEOUT_S = 10.0

# Always used with fullmatch: "$" would also accept a newline at the end.
_REQUEST_ID = re.compile(r"[A-Za-z0-9._-]{1,64}")
_ID = re.compile(r"[a-z][a-z0-9]{1,15}")
_KEY = re.compile(r"[A-Za-z0-9._:-]{1,128}")
_LENGTH = re.compile(r"[0-9]{1,18}")
#: Header lines at which Python's parser stops or which it skips: what they, or the lines after them, say is lost.
#: (Its other "defects" are mostly about multipart bodies, which it does not see here.)
_BROKEN_HEADERS = (MissingHeaderBodySeparatorDefect, FirstHeaderLineIsContinuationDefect)
_STATUS = {"out_of_stock": 409, "not_found": 404, "idempotency_key_reused": 422}


def _match(parts: list[str]) -> tuple[str, str] | None:
    """``(route template, method)`` of a path, or ``None``: the path decides first, then the method."""
    first, n = parts[0] if parts else "", len(parts)
    if n == 1 and first in ("health", "metrics"):
        return f"/{first}", "GET"
    if n == 1 and first in ("orders", "reviews"):
        return f"/{first}", "POST"
    if n == 3 and first == "users" and parts[2] == "orders":
        return "/users/{user}/orders", "GET"
    if n == 2 and first == "products":
        return "/products/{product}", "GET"
    if n == 3 and first == "products" and parts[2] == "also-bought":
        return "/products/{product}/also-bought", "GET"
    if n == 3 and first == "categories" and parts[2] == "top-sellers":
        return "/categories/{category}/top-sellers", "GET"
    if parts == ["reports", "revenue"]:
        return "/reports/revenue", "GET"
    return None


#: Methods answered with 405 where they do not fit; any other one gets 501.
KNOWN_METHODS = ("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS")


def _dump(payload: Any) -> bytes:
    return json.dumps(payload, sort_keys=True, separators=(",", ":")).encode()


class BadRequest(Exception):
    """A 400 (or another 4xx) with an error code."""

    def __init__(self, code: str, status: int = 400) -> None:
        """Keep the status beside the code."""
        super().__init__(code)
        self.status = status


class _RequestReader(io.RawIOBase):
    """Reads a socket with one deadline for the whole request.

    A plain socket timeout starts again with every byte, so a client that sends one
    byte every few seconds would hold its thread for ever.
    """

    def __init__(self, sock: socket.socket) -> None:
        """Wait for the first request."""
        self._sock = sock
        self.next_request()

    def next_request(self) -> None:
        """An idle connection has ``SOCKET_TIMEOUT_S``; the request has it again from its first byte on."""
        self._idle = True
        self._deadline = time.monotonic() + SOCKET_TIMEOUT_S

    def readable(self) -> bool:
        """``io.BufferedReader`` asks."""
        return True

    def readinto(self, buffer) -> int:
        """Read what is there; ``TimeoutError`` once the time is over."""
        left = self._deadline - time.monotonic()
        if left <= 0:
            raise TimeoutError("the request did not arrive in time")
        self._sock.settimeout(left)
        try:
            size = self._sock.recv_into(buffer)
        finally:
            self._sock.settimeout(SOCKET_TIMEOUT_S)  # what the answer may take
        if self._idle:
            self._idle, self._deadline = False, time.monotonic() + SOCKET_TIMEOUT_S
        return size


def _int(query: dict, name: str, default: int, lo: int, hi: int) -> int:
    try:
        v = int(query.get(name, [str(default)])[0])
    except ValueError as exc:
        raise BadRequest(f"invalid_{name}") from exc
    if not lo <= v <= hi:
        raise BadRequest(f"invalid_{name}")
    return v


def _make_handler(service: ShopService) -> type[BaseHTTPRequestHandler]:
    """Build a handler class bound to ``service``."""
    ids = itertools.count(1)
    id_lock = threading.Lock()

    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"
        # Headers and body go out in two writes; without TCP_NODELAY the body waits
        # for the client's delayed ACK (about 40 ms) on every keep-alive request.
        disable_nagle_algorithm = True
        timeout = SOCKET_TIMEOUT_S
        unread = False  # part of the request is still on the socket when the answer goes out

        def setup(self) -> None:
            """Read through :class:`_RequestReader` instead of the plain socket file."""
            super().setup()
            self.rfile.close()
            self._reader = _RequestReader(self.connection)
            self.rfile = io.BufferedReader(self._reader)

        def handle_one_request(self) -> None:
            """Every request on a kept connection gets its own deadline."""
            self._reader.next_request()
            super().handle_one_request()

        def _new_id(self) -> str:
            with id_lock:
                return f"req-{next(ids):06d}"

        def _send(self, status: int, body: bytes, route: str, model: str, started: float, request_id: str,
                  headers: list[tuple[str, str]]) -> None:
            duration = time.perf_counter() - started
            service.m_requests.inc(method=self.command, route=route, status=str(status), model=model)
            service.m_http_latency.observe(duration)
            log_event(LOGGER, "http_request", request_id, method=self.command, route=route, path=self.path,
                      status=status, model=model, duration_ms=round(duration * 1000, 3))
            self.send_response(status)
            self.send_header("Content-Type", "text/plain; version=0.0.4; charset=utf-8" if route == "/metrics"
                             else "application/json")
            self.send_header("Content-Length", str(len(body)))
            self.send_header("X-Request-ID", request_id)
            if self.close_connection:
                self.send_header("Connection", "close")
            for name, value in headers:
                self.send_header(name, value)
            self.end_headers()
            if self.command != "HEAD":  # a HEAD answer has headers only
                self.wfile.write(body)
            if self.unread:
                self._drain()

        def _drain(self) -> None:
            """Take in what the client is still sending, for at most a second and 1 MB.

            Closing a socket with unread bytes resets the connection, and the reset
            can overtake the answer: the client would see an error instead of the 4xx.
            """
            left, deadline = 1_048_576, time.monotonic() + 1.0
            try:
                self.connection.shutdown(socket.SHUT_WR)
                while left > 0 and (wait := deadline - time.monotonic()) > 0:
                    self.connection.settimeout(wait)
                    chunk = self.connection.recv(65_536)
                    if not chunk:
                        break
                    left -= len(chunk)
            except OSError:  # a timeout, or the client is gone: close now
                pass

        def send_error(self, code: int, message: str | None = None, explain: str | None = None) -> None:
            """What http.server refuses itself (a malformed request, an unknown method) in this API's shape."""
            self.close_connection = self.unread = True
            self.request_version = "HTTP/1.1"  # always send a status line, also when no version was understood
            if not self.command:
                self.path = ""  # the request line was refused: do not log the path of the request before it
            self.command = self.command if self.command in KNOWN_METHODS else "other"  # it becomes a metric label
            self._send(code, _dump({"error": "unsupported_method" if code == 501 else "malformed_request"}),
                       "unknown", "", time.perf_counter(), self._new_id(), [])

        def _body(self) -> bytes:
            """The request body; everything that leaves bytes unread also closes the connection."""
            lengths = set(self.headers.get_all("Content-Length", []))
            chunked = self.headers.get("Transfer-Encoding") is not None
            keep, self.close_connection, self.unread = self.close_connection, True, True  # until it has been read
            # "Content-Length : 5", a line without a colon or a bare carriage return can end the headers early for the
            # parser (what is left becomes the payload): there may be a body that we do not know of.
            if getattr(self.headers, "get_payload", str)() or any(
                    isinstance(defect, _BROKEN_HEADERS) for defect in getattr(self.headers, "defects", ())):
                raise BadRequest("invalid_headers")
            if chunked or (not lengths and self.command == "POST"):
                raise BadRequest("length_required", 411)
            length = lengths.pop() if len(lengths) == 1 else "" if lengths else "0"
            if not _LENGTH.fullmatch(length):
                raise BadRequest("invalid_content_length")
            if int(length) > MAX_BODY_BYTES:
                raise BadRequest("body_too_large", 413)
            try:
                body = self.rfile.read(int(length))
            except TimeoutError as exc:
                raise BadRequest("request_timeout", 408) from exc
            if len(body) < int(length):
                raise BadRequest("incomplete_body")
            self.close_connection, self.unread = keep, False
            return body

        def _read(self, route: str, model: str, op: str, *args) -> tuple[str, int, bytes, list]:
            if model == "all":
                return route, 200, _dump({"model": "all", **service.compare(op, *args)}), [("X-Model", "all")]
            result, cost = service.call(model, op, *args)
            return route, 200, _dump({"model": model, "result": result, "cost": cost.view()}), \
                [("X-Model", model), ("X-Round-Trips", str(cost.round_trips)), ("X-Items-Read", str(cost.reads))]

        def _run(self, route: str, parts: list[str], query: dict, body: bytes) -> tuple[str, int, bytes, list]:
            """Answer a request whose path and method are known to fit ``route``."""
            if route == "/health":
                return route, 200, _dump({"status": "ok", "models": list(MODELS)}), []
            if route == "/metrics":
                service.refresh_metrics()
                return route, 200, service.registry.expose().encode(), []
            model = query.get("model", ["sql"])[0]
            if model not in MODELS and not (model == "all" and self.command == "GET"):
                raise BadRequest("invalid_model")
            if route == "/users/{user}/orders":
                if not _ID.fullmatch(parts[1]):
                    raise BadRequest("invalid_user")
                return self._read(route, model, "order_history", parts[1], _int(query, "limit", 5, 1, 100))
            if route in ("/products/{product}", "/products/{product}/also-bought"):
                if not _ID.fullmatch(parts[1]):
                    raise BadRequest("invalid_product")
                if route == "/products/{product}":
                    return self._read(route, model, "product_page", parts[1])
                return self._read(route, model, "also_bought", parts[1], _int(query, "n", 5, 1, 50))
            if route == "/categories/{category}/top-sellers":
                if parts[1] not in CATEGORIES:
                    raise BadRequest("invalid_category")
                return self._read(route, model, "top_sellers", parts[1], _int(query, "n", 5, 1, 50))
            if route == "/reports/revenue":
                return self._read(route, model, "revenue_report")
            return self._order(model, body) if route == "/orders" else self._review(model, body)

        def _json(self, body: bytes) -> dict:
            try:
                data = json.loads(body or b"null")
            except (ValueError, RecursionError) as exc:  # RecursionError: thousands of nested brackets
                raise BadRequest("invalid_json") from exc
            if not isinstance(data, dict):
                raise BadRequest("invalid_json")
            return data

        def _order(self, model: str, body: bytes) -> tuple[str, int, bytes, list]:
            data = self._json(body)
            user, raw = data.get("user_id"), data.get("items")
            if not isinstance(user, str) or not _ID.fullmatch(user):
                raise BadRequest("invalid_user")
            if not isinstance(raw, list):
                raise BadRequest("invalid_items")
            items = []
            for it in raw:
                if not (isinstance(it, dict) and isinstance(it.get("product_id"), str)
                        and _ID.fullmatch(it["product_id"]) and isinstance(it.get("qty"), int) and not isinstance(it.get("qty"), bool)):
                    raise BadRequest("invalid_items")
                items.append((it["product_id"], it["qty"]))
            key = self.headers.get("Idempotency-Key")
            if key is not None and not _KEY.fullmatch(key):
                raise BadRequest("invalid_idempotency_key")
            try:
                result, cost = service.call(model, "place_order", user, items, service.new_order_id(model),
                                            int(service.clock.now_ms()), key)
            except ValueError as exc:
                raise BadRequest("invalid_items") from exc
            status = 200 if result["duplicate"] else 201
            return "/orders", status, _dump({"model": model, "result": result, "cost": cost.view()}), \
                [("X-Model", model), ("X-Round-Trips", str(cost.round_trips)), ("X-Items-Read", str(cost.reads))]

        def _review(self, model: str, body: bytes) -> tuple[str, int, bytes, list]:
            data = self._json(body)
            user, product, rating = data.get("user_id"), data.get("product_id"), data.get("rating")
            if not (isinstance(user, str) and _ID.fullmatch(user)
                    and isinstance(product, str) and _ID.fullmatch(product)):
                raise BadRequest("invalid_ids")
            if not isinstance(rating, int) or isinstance(rating, bool) or not 1 <= rating <= 5:
                raise BadRequest("invalid_rating")
            result, cost = service.call(model, "add_review", service.new_review_id(model), user, product, rating,
                                        int(service.clock.now_ms()))
            return "/reviews", 201, _dump({"model": model, "result": result, "cost": cost.view()}), \
                [("X-Model", model), ("X-Round-Trips", str(cost.round_trips)), ("X-Items-Read", str(cost.reads))]

        def _handle(self) -> None:
            if self.request_version == "HTTP/0.9":  # "GET /path" without a version: no headers, not supported
                self.send_error(505)
                return
            started, given = time.perf_counter(), self.headers.get("X-Request-ID", "")
            request_id = given if _REQUEST_ID.fullmatch(given) else self._new_id()
            route, method, label, headers, model = "unknown", "", "", [], "sql"
            try:
                try:
                    url = urlsplit(self.path)
                except ValueError:  # for example "http://[/x"
                    url = None
                parts = [unquote(p) for p in url.path.strip("/").split("/") if p] if url else []
                query = parse_qs(url.query) if url else {}
                found = _match(parts)
                if found is not None:
                    route, method = found
                    if route not in ("/health", "/metrics"):
                        model = query.get("model", ["sql"])[0]
                        label = model if model in (*MODELS, "all") else "invalid"  # labels come from a fixed set
                body = self._body()  # before any refusal, so the connection can go on after it
                if url is None:
                    raise BadRequest("invalid_target")
                if found is None:
                    raise BadRequest("unknown route", 404)
                if method != self.command:
                    headers = [("Allow", method)]
                    raise BadRequest("method not allowed", 405)
                route, status, out, headers = self._run(route, parts, query, body)
            except BadRequest as exc:
                status, out = exc.status, _dump({"error": str(exc)})
            except StoreError as exc:
                status = _STATUS.get(exc.code, 500)
                out = _dump({"error": exc.code, "message": str(exc), "model": model})
            except Exception as exc:  # a bug: answer, count and log it instead of dropping the connection
                log_event(LOGGER, "internal_error", request_id, route=route, error=f"{type(exc).__name__}: {exc}")
                status, out = 500, _dump({"error": "internal_error"})
            self._send(status, out, route, label, started, request_id, headers)

        do_GET = do_POST = do_PUT = do_PATCH = do_DELETE = do_HEAD = do_OPTIONS = _handle  # noqa: N815

        def log_message(self, format: str, *args: Any) -> None:  # noqa: A002
            """Silence the default access log: the structured line above replaces it."""

    return Handler


def make_server(service: ShopService, host: str = "127.0.0.1", port: int = 0) -> ThreadingHTTPServer:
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
    logging.basicConfig(level=logging.INFO, format="%(message)s")
    srv = make_server(ShopService(), port=DEFAULT_PORT)
    print(f"serving on http://127.0.0.1:{DEFAULT_PORT}: /users/<u>/orders, /products/<p>, "
          "/categories/<c>/top-sellers, /products/<p>/also-bought, /reports/revenue, POST /orders, POST /reviews "
          "(?model=sql|document|wide|graph, reads also all), /health, /metrics  (Ctrl-C to stop)", flush=True)
    srv.serve_forever()
