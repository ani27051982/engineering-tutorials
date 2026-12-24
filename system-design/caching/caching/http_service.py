"""A small product-catalogue HTTP service that combines the caching examples.

Read path:  GET /products/<id>
    TTL cache -> on a miss, single-flight -> database read with retries
    (full-jitter backoff, :mod:`caching.resilience`). A database that keeps
    failing gives ``503`` and the failure is never cached.
Write path: PUT /products/<id> with JSON body ``{"value": ...}``
    cache-aside: write the database, then invalidate the cached entry.
Stats:      GET /stats     cache counters, database counters, single-flight runs (JSON).
Metrics:    GET /metrics   the same and more in Prometheus text format.

Every response carries an ``X-Request-ID`` header (the client's own, or a new
one), and every request writes one JSON log line with that id, the route,
the status, the duration and whether the cache hit.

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
import threading
import time
from collections.abc import Callable
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any

from caching.metrics import Registry, log_event
from caching.resilience import RETRYABLE, call_with_retries
from caching.stampede import CoalescingLoader, SingleFlight
from caching.ttl import TTLCache
from caching.write_policies import FakeDatabase

#: Port used by ``make run`` and ``make run-all`` (assigned to this lesson).
DEFAULT_PORT = 18005

LOGGER = logging.getLogger("caching.http")

_REQUEST_ID = re.compile(r"^[A-Za-z0-9._-]{1,64}$")


class DatabaseUnavailable(Exception):
    """The database failed on every attempt; the request gets a 503."""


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
        self.m_db_errors = r.counter("db_errors_total", "Database read attempts that failed", ("kind",))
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
        except RETRYABLE as exc:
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
        except RETRYABLE as exc:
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
        """Cache-aside write: database first, then drop the cached copy."""
        self.db.write(product_id, value)
        self.cache.delete(product_id)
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

        def _begin(self) -> None:
            self._started = time.perf_counter()
            given = self.headers.get("X-Request-ID", "")
            # Accept the caller's id only if it is short and plain, so it can
            # be logged safely; otherwise make one.
            self._request_id = given if _REQUEST_ID.match(given) else f"req-{next(ids):06d}"
            self._cache_result = None

        def _send(self, status: HTTPStatus, payload: bytes, content_type: str, route: str) -> None:
            self.send_response(status)
            self.send_header("Content-Type", content_type)
            self.send_header("Content-Length", str(len(payload)))
            self.send_header("X-Request-ID", self._request_id)
            self.end_headers()
            duration = time.perf_counter() - self._started
            service.m_requests.inc(method=self.command, route=route, status=str(int(status)))
            service.m_latency.observe(duration)
            fields = {"method": self.command, "route": route, "path": self.path,
                      "status": int(status), "duration_ms": round(duration * 1000, 3)}
            if self._cache_result is not None:
                fields["cache"] = self._cache_result
            log_event(LOGGER, "http_request", self._request_id, **fields)
            # The body goes out last: whoever has the answer finds it counted and logged.
            self.wfile.write(payload)

        def _send_json(self, status: HTTPStatus, body: Any, route: str) -> None:
            self._send(status, json.dumps(body, sort_keys=True).encode(), "application/json", route)

        def _product_id(self) -> str | None:
            parts = self.path.strip("/").split("/")
            if len(parts) == 2 and parts[0] == "products" and parts[1]:
                return parts[1]
            return None

        def do_GET(self) -> None:  # noqa: N802 - name fixed by http.server
            self._begin()
            if self.path == "/stats":
                self._send_json(HTTPStatus.OK, service.stats(), "/stats")
                return
            if self.path == "/metrics":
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
                self._send_json(HTTPStatus.SERVICE_UNAVAILABLE,
                                {"error": "database unavailable", "request_id": self._request_id},
                                "/products/{id}")
                return
            if value is None:
                self._send_json(HTTPStatus.NOT_FOUND, {"error": "no such product"}, "/products/{id}")
            else:
                self._send_json(HTTPStatus.OK, {"id": product_id, "value": value}, "/products/{id}")

        def do_PUT(self) -> None:  # noqa: N802
            self._begin()
            product_id = self._product_id()
            if product_id is None:
                self._send_json(HTTPStatus.NOT_FOUND, {"error": "unknown route"}, "unknown")
                return
            length = int(self.headers.get("Content-Length", "0"))
            try:
                body = json.loads(self.rfile.read(length) or b"{}")
                value = body["value"]
            except (ValueError, KeyError, TypeError):
                self._send_json(HTTPStatus.BAD_REQUEST, {"error": 'expected {"value": ...}'}, "/products/{id}")
                return
            service.update_product(product_id, value)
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
