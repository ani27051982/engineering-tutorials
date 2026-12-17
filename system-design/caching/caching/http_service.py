"""A small product-catalogue HTTP service that combines the caching examples.

Read path:  GET /products/<id>
    TTL cache -> on a miss, single-flight -> FakeDatabase.
Write path: PUT /products/<id> with JSON body ``{"value": ...}``
    cache-aside: write the database, then invalidate the cached entry.
Metrics:    GET /stats
    cache counters, database counters and single-flight executions.

Built on :mod:`http.server` from the standard library so the tutorial has no
dependencies. ``ThreadingHTTPServer`` handles each request on its own thread,
which is exactly the situation in which a cache stampede happens.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import json
import threading
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any

from caching.stampede import CoalescingLoader, SingleFlight
from caching.ttl import TTLCache
from caching.write_policies import FakeDatabase


class ProductCatalogService:
    """Business logic of the service, independent of HTTP so it is easy to test."""

    def __init__(self, db: FakeDatabase, cache: TTLCache) -> None:
        """Serve products from ``db`` through ``cache``."""
        self.db = db
        self.cache = cache
        self.flight = SingleFlight()
        self.loader = CoalescingLoader(cache, db.read, self.flight)

    def get_product(self, product_id: str) -> Any:
        """Return the product value, or None if it does not exist."""
        return self.loader.get(product_id)

    def update_product(self, product_id: str, value: Any) -> None:
        """Cache-aside write: database first, then drop the cached copy."""
        self.db.write(product_id, value)
        self.cache.delete(product_id)

    def stats(self) -> dict[str, Any]:
        """Counters for GET /stats."""
        return {
            "cache": self.cache.stats.as_dict(),
            "db": self.db.counters(),
            "single_flight_executions": self.flight.executions,
        }


def _make_handler(service: ProductCatalogService) -> type[BaseHTTPRequestHandler]:
    """Build a request handler class bound to ``service`` (http.server needs a class)."""

    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"

        def _send_json(self, status: HTTPStatus, body: Any) -> None:
            payload = json.dumps(body, sort_keys=True).encode()
            self.send_response(status)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(payload)))
            self.end_headers()
            self.wfile.write(payload)

        def _product_id(self) -> str | None:
            parts = self.path.strip("/").split("/")
            if len(parts) == 2 and parts[0] == "products" and parts[1]:
                return parts[1]
            return None

        def do_GET(self) -> None:  # noqa: N802 - name fixed by http.server
            if self.path == "/stats":
                self._send_json(HTTPStatus.OK, service.stats())
                return
            product_id = self._product_id()
            if product_id is None:
                self._send_json(HTTPStatus.NOT_FOUND, {"error": "unknown route"})
                return
            value = service.get_product(product_id)
            if value is None:
                self._send_json(HTTPStatus.NOT_FOUND, {"error": "no such product"})
            else:
                self._send_json(HTTPStatus.OK, {"id": product_id, "value": value})

        def do_PUT(self) -> None:  # noqa: N802
            product_id = self._product_id()
            if product_id is None:
                self._send_json(HTTPStatus.NOT_FOUND, {"error": "unknown route"})
                return
            length = int(self.headers.get("Content-Length", "0"))
            try:
                body = json.loads(self.rfile.read(length) or b"{}")
                value = body["value"]
            except (ValueError, KeyError, TypeError):
                self._send_json(HTTPStatus.BAD_REQUEST, {"error": 'expected {"value": ...}'})
                return
            service.update_product(product_id, value)
            self._send_json(HTTPStatus.OK, {"id": product_id, "value": value})

        def log_message(self, format: str, *args: Any) -> None:  # noqa: A002
            """Silence the default per-request logging to keep test output clean."""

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


if __name__ == "__main__":  # pragma: no cover - manual demo
    demo_db = FakeDatabase({f"p{i}": f"product {i}" for i in range(10)})
    srv = make_server(ProductCatalogService(demo_db, TTLCache(ttl=30)), port=8080)
    print("serving on http://127.0.0.1:8080/products/p1  (Ctrl-C to stop)")
    srv.serve_forever()
