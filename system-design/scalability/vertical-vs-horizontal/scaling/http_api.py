"""HTTP front end: one app replica of the catalogue, with ``/metrics``.

Routes (JSON in and out, except ``/metrics``):

* ``GET /products/<id>``: the read-heavy endpoint. ``?consistency=`` picks the
  read policy: ``eventual`` (default: node cache, then a replica), ``primary``,
  ``read_your_writes`` (send the ``X-Min-LSN`` you got from your last write) or
  ``monotonic`` (send an ``X-Session`` id; you stick to one replica). The
  answer says where it came from (``X-Read-Source``) and which version it is
  (``X-LSN``). 404 for an unknown product.
* ``PUT /products/<id>`` body ``{"name", "price_cents", "stock"}``: create or
  replace; answers the product and the write's LSN (also in ``X-LSN``).
* ``POST /orders`` body ``{"items": [{"product_id", "qty"}, ...]}``: the
  write-heavy endpoint. Reserves stock for every item under the striped locks,
  all or nothing: 201 the order; 409 ``out_of_stock``; 404 ``unknown_product``;
  400 malformed.
* ``GET /plan?rps=<n>``: the decision guide for that load (vertical or
  horizontal, with the cost of each), from :func:`scaling.cost.advise`.
* ``GET /health`` and ``GET /metrics`` (Prometheus text format 0.0.4).

Every response carries ``X-Request-ID`` (the caller's if it is short and
plain, otherwise a new ``req-000001``), and every request writes one JSON log
line with it, the route, the status, where a read was served from and how
long an order waited for its locks.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import itertools
import json
import logging
import re
import sys
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any
from urllib.parse import parse_qs, unquote, urlsplit

from scaling.cache import LocalCache
from scaling.catalog import Catalog, OutOfStock, UnknownProduct
from scaling.clock import SystemClock
from scaling.cost import advise
from scaling.metrics import Registry, log_event
from scaling.store import POLICIES, ReplicatedStore

#: Port used by ``make run`` and ``make run-all`` (assigned to this lesson).
DEFAULT_PORT = 18131

LOGGER = logging.getLogger("scaling.http")

_REQUEST_ID = re.compile(r"^[A-Za-z0-9._-]{1,64}$")
_PRODUCT_ID = re.compile(r"^[A-Za-z0-9._-]{1,64}$")


class Service:
    """One app replica: the catalogue, its store and cache, and its metrics registry."""

    def __init__(self, catalog: Catalog) -> None:
        """Wrap ``catalog`` and register every metric."""
        self.catalog = catalog
        store, locks, cache = catalog.store, catalog.locks, catalog.cache
        r = self.registry = Registry()
        self.m_requests = r.counter("http_requests_total", "HTTP requests by method, route template and status",
                                    ("method", "route", "status"))
        self.m_latency = r.histogram("http_request_duration_seconds", "server time per request")
        self.m_reads = r.counter("catalog_reads_total", "product reads by where they were served from", ("source",))
        self.m_stale = r.counter("catalog_stale_reads_total",
                                 "reads that returned an older version than the primary held", ("source",))
        self.m_orders = r.counter("catalog_orders_total", "orders by result", ("result",))
        self.m_units = r.counter("catalog_units_sold_total", "units reserved by placed orders")
        r.counter("catalog_lock_acquisitions_total", "stripe locks taken", fn=lambda: locks.acquired)
        r.counter("catalog_lock_contended_total", "stripe locks that were busy when asked for",
                  fn=lambda: locks.contended)
        r.counter("catalog_lock_wait_seconds_total", "time spent waiting for stripe locks", fn=lambda: locks.wait_s)
        r.gauge("catalog_lock_stripes", "number of stripe locks (1 = one global lock)", fn=lambda: locks.stripes)
        r.gauge("catalog_primary_lsn", "log sequence number of the last write", fn=lambda: store.primary_lsn)
        self.m_lag = r.gauge("catalog_replica_lag_writes", "writes the replica has not applied yet", ("replica",))
        self.m_lag_ms = r.gauge("catalog_replica_lag_ms", "configured replication delay of the replica",
                                ("replica",))
        if cache is not None:
            r.counter("cache_hits_total", "node cache hits", fn=lambda: cache.hits)
            r.counter("cache_misses_total", "node cache misses (absent or expired)", fn=lambda: cache.misses)
            r.counter("cache_invalidations_total", "cache invalidations sent by writes",
                      fn=lambda: cache.invalidations)
            r.gauge("cache_entries", "entries in the node cache", fn=lambda: len(cache))

    def expose(self) -> str:
        """Refresh the per-replica gauges and render the registry."""
        store = self.catalog.store
        primary = store.primary_lsn
        for i, lag in enumerate(store.lags):
            self.m_lag.set(primary - store.applied_lsn(i), replica=str(i))
            self.m_lag_ms.set(lag, replica=str(i))
        return self.registry.expose()


def _json(status: int, payload: Any, headers: tuple = ()) -> tuple[int, bytes, tuple]:
    return status, json.dumps(payload, sort_keys=True, separators=(",", ":")).encode(), headers


def _make_handler(service: Service) -> type[BaseHTTPRequestHandler]:
    """Build a handler class bound to ``service`` (http.server wants a class)."""
    ids = itertools.count(1)
    id_lock = threading.Lock()
    catalog = service.catalog

    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"
        # Headers and body go out in two writes; with Nagle's algorithm on, the body then
        # waits for the client's delayed ACK (about 40 ms on Linux) on every keep-alive request.
        disable_nagle_algorithm = True

        def _body(self) -> Any:
            raw = self.rfile.read(int(self.headers.get("Content-Length", "0") or 0))
            try:
                return json.loads(raw or b"{}")
            except (ValueError, UnicodeDecodeError) as err:
                raise ValueError(f"body is not valid JSON: {err}") from None

        def _get_product(self, pid: str, query: dict, fields: dict) -> tuple[int, bytes, tuple]:
            policy = query.get("consistency", ["eventual"])[0]
            if policy not in POLICIES:
                raise ValueError(f"consistency must be one of {', '.join(POLICIES)}")
            raw_lsn = self.headers.get("X-Min-LSN", "0") or "0"
            if not raw_lsn.isdigit():
                raise ValueError("X-Min-LSN must be a non-negative integer")
            product, source, lsn = catalog.get_product(pid, policy, int(raw_lsn), self.headers.get("X-Session", ""))
            if product is None:
                return _json(404, {"error": "unknown_product"})
            kind = "replica" if source.startswith("replica") else source
            service.m_reads.inc(source=kind)
            if lsn < catalog.store.latest_lsn(pid):
                service.m_stale.inc(source=kind)
            fields.update(source=source, lsn=lsn, consistency=policy)
            return _json(200, product, (("X-Read-Source", source), ("X-LSN", str(lsn))))

        def _put_product(self, pid: str, fields: dict) -> tuple[int, bytes, tuple]:
            body = self._body()
            name, price, stock = body.get("name", pid), body.get("price_cents"), body.get("stock")
            for label, value in (("price_cents", price), ("stock", stock)):
                if not isinstance(value, int) or isinstance(value, bool) or value < 0:
                    raise ValueError(f"{label} must be a non-negative integer")
            lsn = catalog.put_product(pid, str(name), price, stock)
            fields.update(lsn=lsn)
            return _json(200, {"product": {"id": pid, "name": str(name), "price_cents": price, "stock": stock},
                               "lsn": lsn}, (("X-LSN", str(lsn)),))

        def _post_order(self, fields: dict) -> tuple[int, bytes, tuple]:
            body = self._body()
            items = body.get("items")
            if not isinstance(items, list) or not items or len(items) > 50:
                raise ValueError("items must be a list of 1 to 50 {product_id, qty}")
            parsed = []
            for item in items:
                pid, qty = (item or {}).get("product_id"), (item or {}).get("qty")
                if not isinstance(pid, str) or not _PRODUCT_ID.match(pid):
                    raise ValueError("product_id must be 1 to 64 letters, digits, '.', '_' or '-'")
                if not isinstance(qty, int) or isinstance(qty, bool) or not 0 < qty <= 1_000:
                    raise ValueError("qty must be an integer from 1 to 1000")
                parsed.append((pid, qty))
            try:
                order = catalog.place_order(parsed)
            except OutOfStock as err:
                service.m_orders.inc(result="out_of_stock")
                return _json(409, {"error": "out_of_stock", "product_id": err.args[0]})
            except UnknownProduct as err:
                service.m_orders.inc(result="unknown_product")
                return _json(404, {"error": "unknown_product", "product_id": err.args[0]})
            service.m_orders.inc(result="placed")
            service.m_units.inc(sum(q for _, q in order.items))
            fields.update(lsn=order.lsn, lock_wait_ms=order.lock_wait_ms, order_id=order.order_id)
            return _json(201, {"order_id": order.order_id, "items": [{"product_id": p, "qty": q}
                                                                     for p, q in order.items],
                               "lsn": order.lsn, "lock_wait_ms": order.lock_wait_ms}, (("X-LSN", str(order.lsn)),))

        def _route(self, method: str, parts: list[str], query: dict, fields: dict) -> tuple[str, tuple]:
            if method == "GET" and parts == ["health"]:
                return "/health", _json(200, {"status": "ok"})
            if method == "GET" and parts == ["metrics"]:
                return "/metrics", (200, service.expose().encode(), ())
            if method == "GET" and parts == ["plan"]:
                raw = query.get("rps", [""])[0]
                if not raw.isdigit() or not 0 < int(raw) <= 10_000_000:
                    raise ValueError("rps must be an integer from 1 to 10,000,000")
                return "/plan", _json(200, advise(int(raw)))
            if parts == ["orders"]:
                return "/orders", (self._post_order(fields) if method == "POST" else _json(405, {"error":
                                                                                              "method not allowed"}))
            if len(parts) == 2 and parts[0] == "products":
                if not _PRODUCT_ID.match(parts[1]):
                    return "/products/{id}", _json(400, {"error": "invalid_request", "message": "bad product id"})
                if method == "GET":
                    return "/products/{id}", self._get_product(parts[1], query, fields)
                if method == "PUT":
                    return "/products/{id}", self._put_product(parts[1], fields)
                return "/products/{id}", _json(405, {"error": "method not allowed"})
            return "unknown", _json(404, {"error": "unknown route"})

        def _handle(self, method: str) -> None:
            started = time.perf_counter()
            given = self.headers.get("X-Request-ID", "")
            if _REQUEST_ID.match(given):
                request_id = given
            else:
                with id_lock:
                    request_id = f"req-{next(ids):06d}"
            url = urlsplit(self.path)
            parts = [unquote(p) for p in url.path.strip("/").split("/") if p]
            query = parse_qs(url.query)
            fields: dict = {}
            route = "unknown"
            try:
                route, (status, body, headers) = self._route(method, parts, query, fields)
            except ValueError as err:
                status, body, headers = _json(400, {"error": "invalid_request", "message": str(err)})
                route = {"orders": "/orders", "products": "/products/{id}", "plan": "/plan"}.get(
                    parts[0] if parts else "", "unknown")
            duration = time.perf_counter() - started
            # Count before sending: once a client holds its response, the request is already in /metrics.
            service.m_requests.inc(method=method, route=route, status=str(status))
            service.m_latency.observe(duration)
            log_event(LOGGER, "http_request", request_id, method=method, route=route, path=url.path, status=status,
                      duration_ms=round(duration * 1000, 3), **fields)
            self.send_response(status)
            self.send_header("Content-Type", "text/plain; version=0.0.4; charset=utf-8" if route == "/metrics"
                             else "application/json")
            self.send_header("Content-Length", str(len(body)))
            self.send_header("X-Request-ID", request_id)
            for name, value in headers:
                self.send_header(name, value)
            self.end_headers()
            self.wfile.write(body)

        def do_GET(self) -> None:  # noqa: N802 - name fixed by http.server
            self._handle("GET")

        def do_POST(self) -> None:  # noqa: N802
            self._handle("POST")

        def do_PUT(self) -> None:  # noqa: N802
            self._handle("PUT")

        def log_message(self, format: str, *args: Any) -> None:  # noqa: A002
            """Silence the default access log: the structured line above replaces it."""

    return Handler


class _Server(ThreadingHTTPServer):
    """A threading server that logs a handler crash as one JSON line instead of a traceback."""

    daemon_threads = True

    def handle_error(self, request: Any, client_address: Any) -> None:
        """Called by socketserver when a handler raised; the connection is then closed."""
        log_event(LOGGER, "handler_crashed", None, error=repr(sys.exc_info()[1]))


def make_server(service: Service, host: str = "127.0.0.1", port: int = 0) -> ThreadingHTTPServer:
    """Create (not start) a server; ``port=0`` picks a free port."""
    return _Server((host, port), _make_handler(service))


def serve_in_background(server: ThreadingHTTPServer, poll_interval: float = 0.05) -> threading.Thread:
    """Run ``serve_forever`` on a daemon thread; a short poll keeps shutdown fast."""
    thread = threading.Thread(target=server.serve_forever, kwargs={"poll_interval": poll_interval}, daemon=True)
    thread.start()
    return thread


def build_service(clock=None, stripes: int = 64, replica_lags_ms: tuple[float, ...] = (50.0, 200.0),
                  cache_items: int = 10_000, cache_ttl_ms: float = 5_000.0, work_s: float = 0.0) -> Service:
    """A catalogue replica: store with two lagging replicas, node cache, striped locks."""
    clock = clock or SystemClock()
    store = ReplicatedStore(clock, replica_lags_ms)
    cache = LocalCache(cache_items, cache_ttl_ms, clock) if cache_items else None
    return Service(Catalog(store, stripes=stripes, cache=cache, work_s=work_s))


def demo_service() -> Service:
    """What ``make run`` serves: 1,000 products (p0000 to p0999), stock 1,000 each; replicas 50 and 200 ms behind."""
    service = build_service()
    for i in range(1_000):
        service.catalog.put_product(f"p{i:04d}", f"product {i}", 1_000 + i, 1_000)
    return service


if __name__ == "__main__":  # pragma: no cover - manual demo
    logging.basicConfig(level=logging.INFO, format="%(message)s")
    srv = make_server(demo_service(), port=DEFAULT_PORT)
    print(f"serving on http://127.0.0.1:{DEFAULT_PORT}: GET|PUT /products/<id>, POST /orders, GET /plan?rps=, "
          "/health, /metrics  (Ctrl-C to stop)", flush=True)
    srv.serve_forever()
