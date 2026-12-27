"""A small product-catalogue HTTP service that combines the caching examples.

Read path:  GET /products/<id>
    TTL cache -> on a miss, single-flight -> database read with retries
    (full-jitter backoff, :mod:`caching.resilience`). A database that keeps
    failing gives ``503`` and the failure is never cached.
Write path: PUT /products/<id> with JSON body ``{"value": ...}``
    cache-aside: write the database, then invalidate the cached entry. The
    invalidation also cuts off loads that began before the write, so the old
    row cannot come back into the cache (:meth:`CoalescingLoader.invalidate`).
    That holds inside this process; a second server process has its own
    cache and keeps its copy until the TTL.
Stats:      GET /stats     cache counters, database counters, single-flight runs (JSON).
Metrics:    GET /metrics   the same and more in Prometheus text format.

Every response carries an ``X-Request-ID`` header (the client's own, or a new
one), and every request writes one JSON log line with that id, the route,
the status, the duration and whether the cache hit. That includes requests
that are refused before they reach a route: a body over 64 KB, a wrong
``Content-Length``, a malformed header line (it can hide one), a method other
than GET and PUT. A client that sends nothing for 10 seconds is cut off.

Built on :mod:`http.server` from the standard library so the tutorial has no
dependencies. ``ThreadingHTTPServer`` handles each request on its own thread,
which is exactly the situation in which a cache stampede happens.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import itertools
import json
import logging
import random
import re
import socket
import threading
import time
import traceback
from collections.abc import Callable
from email.message import Message
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any

from caching.metrics import Registry, log_event
from caching.resilience import call_with_retries
from caching.stampede import CoalescingLoader, SingleFlight
from caching.ttl import TTLCache
from caching.write_policies import FakeDatabase

#: Port used by ``make run`` and ``make run-all`` (assigned to this lesson).
DEFAULT_PORT = 18005

LOGGER = logging.getLogger("caching.http")

_REQUEST_ID = re.compile(r"^[A-Za-z0-9._-]{1,64}$")

#: Limits on what one client may send or hold.
MAX_BODY_BYTES = 64 * 1024
MAX_PRODUCT_ID_LENGTH = 64
SOCKET_TIMEOUT_S = 10


class DatabaseUnavailable(Exception):
    """The database cannot be reached or timed out (reads: on every attempt); the request gets a 503."""


class _Refused(Exception):
    """The body of this request will not be read: answer ``status`` and close the connection."""

    def __init__(self, status: int, message: str) -> None:
        super().__init__(message)
        self.status = status


class ProductCatalogService:
    """Business logic of the service, independent of HTTP so it is easy to test."""

    def __init__(
        self,
        db: FakeDatabase,
        cache: TTLCache,
        registry: Registry | None = None,
        db_attempts: int = 3,
        sleep: Callable[[float], Any] = time.sleep,
        seed: int = 0,
    ) -> None:
        """Serve products from ``db`` through ``cache``.

        ``db_attempts`` database tries per miss (with full-jitter backoff
        between them, slept with ``sleep``); ``seed`` makes the jitter
        reproducible in tests.
        """
        self.db = db
        self.cache = cache
        self.flight = SingleFlight()
        self.db_attempts = db_attempts
        self._sleep = sleep
        self._rng = random.Random(seed)
        self._rng_lock = threading.Lock()
        self.registry = registry or Registry()
        self._init_metrics()
        self.loader = CoalescingLoader(cache, self._load, self.flight)

    def _init_metrics(self) -> None:
        r = self.registry
        self.m_requests = r.counter("http_requests_total", "HTTP requests by method, route and status",
                                    ("method", "route", "status"))
        self.m_latency = r.histogram("http_request_duration_seconds", "HTTP request latency in seconds")
        self.m_lookups = r.counter("cache_lookups_total", "Product lookups by result (hit, load, shared)",
                                   ("result",))
        self.m_db_reads = r.counter("db_reads_total", "Database read attempts")
        self.m_db_errors = r.counter("db_errors_total", "Database calls that failed", ("kind",))
        self.m_db_retries = r.counter("db_retries_total", "Database reads retried after a retryable error")
        self.m_invalidations = r.counter("cache_invalidations_total", "Cache deletes after a database write")
        r.gauge("cache_entries", "Entries currently stored in the cache (live or expired)",
                fn=lambda: len(self.cache))
        r.counter("cache_evictions_total", "Entries evicted for capacity", fn=lambda: self.cache.stats.evictions)
        r.counter("cache_expirations_total", "Entries dropped after their TTL",
                  fn=lambda: self.cache.stats.expirations)
        r.counter("single_flight_executions_total", "Loader runs (one per coalesced group of misses)",
                  fn=lambda: self.flight.executions)

    def _read_once(self, product_id: str) -> Any:
        self.m_db_reads.inc()
        try:
            return self.db.read(product_id)
        except OSError as exc:  # timeouts, refused connections, no route to host, ...
            self.m_db_errors.inc(kind=type(exc).__name__)
            raise

    def _load(self, product_id: str) -> Any:
        """Database read behind the cache: retried on timeouts with jittered backoff."""
        with self._rng_lock:
            rng = random.Random(self._rng.random())
        try:
            return call_with_retries(
                lambda: self._read_once(product_id),
                attempts=self.db_attempts,
                rng=rng,
                sleep=self._sleep,
                on_retry=lambda attempt, exc, delay: self.m_db_retries.inc(),
            )
        except OSError as exc:
            raise DatabaseUnavailable(str(exc)) from exc

    def lookup(self, product_id: str) -> tuple[Any, str]:
        """Return ``(value, source)``; source is ``hit``, ``load`` or ``shared``."""
        value, source = self.loader.get_with_source(product_id)
        self.m_lookups.inc(result=source)
        return value, source

    def get_product(self, product_id: str) -> Any:
        """Return the product value, or None if it does not exist."""
        return self.lookup(product_id)[0]

    def update_product(self, product_id: str, value: Any) -> None:
        """Cache-aside write: database first, then drop the cached copy.

        A write is not retried here: after a timeout nobody knows whether it
        was saved, so the client gets the error and decides.
        """
        try:
            self.db.write(product_id, value)
        except OSError as exc:
            self.m_db_errors.inc(kind=type(exc).__name__)
            raise DatabaseUnavailable(str(exc)) from exc
        finally:
            # Also after an error: a write that timed out may still have been saved.
            self.loader.invalidate(product_id)
            self.m_invalidations.inc()

    def stats(self) -> dict[str, Any]:
        """Counters for GET /stats."""
        return {
            "cache": self.cache.stats.as_dict(),
            "db": self.db.counters(),
            "single_flight_executions": self.flight.executions,
        }


def _make_handler(service: ProductCatalogService) -> type[BaseHTTPRequestHandler]:
    """Build a request handler class bound to ``service`` (http.server needs a class)."""
    ids = itertools.count(1)

    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"
        # Headers and body go out in two writes; with Nagle's algorithm on,
        # the body then waits for the client's delayed ACK (about 40 ms on
        # Linux) on every keep-alive request. TCP_NODELAY removes that stall.
        disable_nagle_algorithm = True

        # A silent client must not hold its thread for ever.
        timeout = SOCKET_TIMEOUT_S

        def handle_one_request(self) -> None:
            # A request that cannot be parsed must not be logged with the id
            # and the path of the previous one on this connection.
            self.headers, self.path = Message(), ""
            super().handle_one_request()

        def _begin(self) -> None:
            self._started = time.perf_counter()
            given = self.headers.get("X-Request-ID", "")
            # Accept the caller's id only if it is short and plain, so it can
            # be logged safely; otherwise make one.
            self._request_id = given if _REQUEST_ID.match(given) else f"req-{next(ids):06d}"
            self._cache_result = None
            self._answered = False

        def _guard(self, handle: Callable[[], None]) -> None:
            """Read the body, run ``handle``, and answer even when one of them fails."""
            self._begin()
            try:
                self._body = self._read_body()
                handle()
            except _Refused as refused:
                self._refuse(refused.status, str(refused))
            except Exception as exc:  # noqa: BLE001 - the last resort: a bug must not end in silence
                if self._answered:
                    raise  # the client went away while the answer was on its way
                log_event(LOGGER, "unhandled_error", self._request_id, error=repr(exc),
                          traceback=traceback.format_exc())
                self._send_json(HTTPStatus.INTERNAL_SERVER_ERROR,
                                {"error": "internal error", "request_id": self._request_id}, self._route())

        def _read_body(self) -> bytes:
            """The whole body, for every method.

            A body that stays unread on a keep-alive connection is taken for
            the next request, so what cannot be read closes the connection.
            """
            if self.request_version == "HTTP/0.9":  # "GET /path" and nothing else: no headers, no body
                return b""
            if self.headers.defects or self.headers.get_payload():
                # A line without a colon, "Content-Length : 5" or a bare carriage return can end the headers early
                # for the parser: the length after it is lost, and the body would be taken for the next request.
                raise _Refused(HTTPStatus.BAD_REQUEST, "a header line is malformed")
            if "Transfer-Encoding" in self.headers:
                raise _Refused(HTTPStatus.LENGTH_REQUIRED, "send a Content-Length, chunks are not supported")
            given = self.headers.get_all("Content-Length", [])
            if not given:
                if self.command == "PUT":
                    raise _Refused(HTTPStatus.LENGTH_REQUIRED, "a PUT needs a Content-Length")
                return b""
            digits = given[0].strip()
            if len(given) > 1 or not (digits.isascii() and digits.isdigit()):
                raise _Refused(HTTPStatus.BAD_REQUEST, "bad Content-Length")
            if len(digits) > 9 or int(digits) > MAX_BODY_BYTES:
                raise _Refused(HTTPStatus.REQUEST_ENTITY_TOO_LARGE, f"the body may have {MAX_BODY_BYTES} bytes")
            length = int(digits)
            try:
                body = self.rfile.read(length)
            except TimeoutError:
                raise _Refused(HTTPStatus.REQUEST_TIMEOUT, "the body did not arrive in time") from None
            if len(body) < length:
                raise _Refused(HTTPStatus.BAD_REQUEST, "the body ended early")
            return body

        def _refuse(self, status: int, message: str) -> None:
            """Answer without reading the rest of the request, then close the connection."""
            self.close_connection = True
            self._send_json(HTTPStatus(status), {"error": message}, self._route())
            # Closing while the client still sends resets the connection, and
            # it may lose the answer. So say "no more from here" and throw
            # away what still comes, for two seconds at most.
            try:
                self.connection.shutdown(socket.SHUT_WR)
                give_up = time.monotonic() + 2.0
                while (left := give_up - time.monotonic()) > 0:
                    self.connection.settimeout(left)
                    if not self.connection.recv(65536):
                        break
            except OSError:
                pass  # the client is gone

        def send_error(self, code: int, message: str | None = None, explain: str | None = None) -> None:
            """What http.server refuses by itself (bad syntax, unknown method), in this service's shape."""
            # Until the first line is parsed http.server assumes HTTP/0.9,
            # whose answers have no status line and no headers.
            self.request_version = self.protocol_version
            self._begin()
            self._refuse(code, HTTPStatus(code).phrase.lower())

        def _send(self, status: HTTPStatus, payload: bytes, content_type: str, route: str) -> None:
            self._answered = True
            self.send_response(status)
            self.send_header("Content-Type", content_type)
            self.send_header("Content-Length", str(len(payload)))
            self.send_header("X-Request-ID", self._request_id)
            if self.close_connection:
                self.send_header("Connection", "close")
            self.end_headers()
            duration = time.perf_counter() - self._started
            # Only names from this file become label values: every new one is
            # a new time series that lives as long as the process.
            method = self.command if self.command in ("GET", "PUT") else "other"
            service.m_requests.inc(method=method, route=route, status=str(int(status)))
            service.m_latency.observe(duration)
            fields = {"method": method, "route": route, "path": self.path,
                      "status": int(status), "duration_ms": round(duration * 1000, 3)}
            if self._cache_result is not None:
                fields["cache"] = self._cache_result
            log_event(LOGGER, "http_request", self._request_id, **fields)
            # The body goes out last: whoever has the answer finds it counted and logged.
            if self.command != "HEAD":  # an answer to HEAD has no body
                self.wfile.write(payload)

        def _send_json(self, status: HTTPStatus, body: Any, route: str) -> None:
            self._send(status, json.dumps(body, sort_keys=True).encode(), "application/json", route)

        def _path(self) -> str:
            return self.path.partition("?")[0]

        def _route(self) -> str:
            path = self._path()
            if self._product_id() is not None:
                return "/products/{id}"
            return path if path in ("/stats", "/metrics") else "unknown"

        def _product_id(self) -> str | None:
            parts = self._path().strip("/").split("/")
            if len(parts) == 2 and parts[0] == "products" and 0 < len(parts[1]) <= MAX_PRODUCT_ID_LENGTH:
                return parts[1]
            return None

        def do_GET(self) -> None:  # noqa: N802 - name fixed by http.server
            self._guard(self._get)

        def _get(self) -> None:
            path = self._path()
            if path == "/stats":
                self._send_json(HTTPStatus.OK, service.stats(), "/stats")
                return
            if path == "/metrics":
                text = service.registry.expose().encode()
                self._send(HTTPStatus.OK, text, "text/plain; version=0.0.4; charset=utf-8", "/metrics")
                return
            product_id = self._product_id()
            if product_id is None:
                self._send_json(HTTPStatus.NOT_FOUND, {"error": "unknown route"}, "unknown")
                return
            try:
                value, self._cache_result = service.lookup(product_id)
            except DatabaseUnavailable:
                self._send_unavailable()
                return
            if value is None:
                self._send_json(HTTPStatus.NOT_FOUND, {"error": "no such product"}, "/products/{id}")
            else:
                self._send_json(HTTPStatus.OK, {"id": product_id, "value": value}, "/products/{id}")

        def _send_unavailable(self) -> None:
            self._send_json(HTTPStatus.SERVICE_UNAVAILABLE,
                            {"error": "database unavailable", "request_id": self._request_id},
                            "/products/{id}")

        def do_PUT(self) -> None:  # noqa: N802
            self._guard(self._put)

        def _put(self) -> None:
            product_id = self._product_id()
            if product_id is None:
                self._send_json(HTTPStatus.NOT_FOUND, {"error": "unknown route"}, "unknown")
                return
            try:
                value = json.loads(self._body)["value"]
                if value is None:
                    raise ValueError("None means that there is no such row")
                # Refuses what JSON or UTF-8 cannot carry back: NaN, 1e999, half a surrogate pair.
                json.dumps(value, allow_nan=False, ensure_ascii=False).encode()
            except (ValueError, KeyError, TypeError, RecursionError):
                self._send_json(HTTPStatus.BAD_REQUEST, {"error": 'expected {"value": ...}'}, "/products/{id}")
                return
            try:
                service.update_product(product_id, value)
            except DatabaseUnavailable:
                self._send_unavailable()
                return
            self._send_json(HTTPStatus.OK, {"id": product_id, "value": value}, "/products/{id}")

        def log_message(self, format: str, *args: Any) -> None:  # noqa: A002
            """Silence the default access log: the structured line above replaces it."""

    return Handler


def make_server(
    service: ProductCatalogService, host: str = "127.0.0.1", port: int = 0
) -> ThreadingHTTPServer:
    """Create (but do not start) a server. ``port=0`` lets the OS pick a free port."""
    server = ThreadingHTTPServer((host, port), _make_handler(service))
    server.daemon_threads = True
    return server


def serve_in_background(server: ThreadingHTTPServer, poll_interval: float = 0.05) -> threading.Thread:
    """Start ``server.serve_forever`` on a daemon thread and return the thread.

    A short ``poll_interval`` makes ``server.shutdown()`` return quickly, which
    keeps test teardown fast (the default is half a second).
    """
    thread = threading.Thread(
        target=server.serve_forever, kwargs={"poll_interval": poll_interval}, daemon=True
    )
    thread.start()
    return thread


def demo_service() -> ProductCatalogService:
    """The service ``make run`` starts: 1,000 products, 30 s TTL, at most 500 entries."""
    db = FakeDatabase({f"p{i}": f"product {i}" for i in range(1000)})
    return ProductCatalogService(db, TTLCache(ttl=30, max_entries=500, jitter=0.1))


if __name__ == "__main__":  # pragma: no cover - manual demo
    logging.basicConfig(level=logging.INFO, format="%(message)s")
    srv = make_server(demo_service(), port=DEFAULT_PORT)
    print(f"serving on http://127.0.0.1:{DEFAULT_PORT}/products/p1  "
          f"(also /stats and /metrics; Ctrl-C to stop)", flush=True)
    srv.serve_forever()
