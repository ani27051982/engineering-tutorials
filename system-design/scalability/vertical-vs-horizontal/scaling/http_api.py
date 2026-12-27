"""HTTP front end: one app replica of the catalogue, with ``/metrics``.

Routes (JSON in and out, except ``/metrics``):

* ``GET /products/<id>``: the read-heavy endpoint. ``?consistency=`` picks the
  read policy: ``eventual`` (default: node cache, then a replica), ``primary``,
  ``read_your_writes`` (send the ``X-Min-LSN`` you got from your last write) or
  ``monotonic`` (send an ``X-Session`` id; you stick to one replica). The
  answer says where it came from (``X-Read-Source``) and which version it is
  (``X-LSN``). 404 for an unknown product.
* ``PUT /products/<id>`` body ``{"price_cents", "name"?, "stock"?}``: create or
  change; answers the product and the write's LSN (also in ``X-LSN``). A
  ``name`` or ``stock`` left out keeps its value, so a price edit cannot undo
  an order; ``stock`` is an absolute count and a new product needs it.
* ``POST /orders`` body ``{"items": [{"product_id", "qty"}, ...]}``: the
  write-heavy endpoint. Reserves stock for every item with one conditional write
  on the primary, all or nothing: 201 the order; 409 ``out_of_stock``; 404
  ``unknown_product``; 400 malformed. There is no idempotency key: an order
  that is sent again is a second order.
* ``GET /plan?rps=<n>``: the decision guide for that load (vertical or
  horizontal, with the cost of each, or ``shard the database``), from
  :func:`scaling.cost.advise`.
* ``GET /health`` and ``GET /metrics`` (Prometheus text format 0.0.4).

Every response carries ``X-Request-ID`` (the caller's if it is short and
plain, otherwise a new ``req-000001``), and every answered request writes one
JSON log line with it, the route, the status, where a read was served from and
how long a placed order waited for its locks.

A request has 10 s to arrive, headers and body together, so a client that stops
sending cannot hold a thread. A body is read by its ``Content-Length`` and by
nothing else: a length that is no number is a 400, and so is a malformed header
line, which can hide a length; one above 64 KB is a 413, a chunked body or a
POST or PUT without a length a 411. After those the connection is closed,
because where the next request starts is no longer certain.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import io
import itertools
import json
import logging
import re
import socket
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

# Always used with fullmatch: "$" would also accept a newline at the end.
_REQUEST_ID = re.compile(r"[A-Za-z0-9._-]{1,64}")
_PRODUCT_ID = re.compile(r"[A-Za-z0-9._-]{1,64}")
_NUMBER = re.compile(r"[0-9]{1,15}")

MAX_BODY_BYTES = 64 * 1024        # an order of 50 items needs about 5 KB
MAX_NAME_CHARS = 200
REQUEST_TIMEOUT_S = 10.0          # for one request to arrive, headers and body together
MAX_DISCARD_BYTES = 1024 * 1024   # of a refused body, read away so that the answer is not lost
KNOWN_METHODS = ("GET", "POST", "PUT", "DELETE", "HEAD", "PATCH", "OPTIONS")


class Refused(Exception):
    """The body cannot be read safely: answer ``status`` and close the connection."""

    def __init__(self, status: int, error: str, message: str) -> None:
        """Keep the status and the error code beside the message."""
        super().__init__(message)
        self.status, self.error = status, error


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
        self.m_reads = r.counter("catalog_reads_total", "product reads by where they were answered from, 404s included",
                                 ("source",))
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
        self.m_lag_ms = r.gauge("catalog_replica_lag_ms", "age of the oldest write the replica has not applied yet",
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
        for i in range(len(store.lags)):
            self.m_lag.set(max(0, primary - store.applied_lsn(i)), replica=str(i))
            self.m_lag_ms.set(round(store.lag_ms(i), 3), replica=str(i))
        return self.registry.expose()


def _json(status: int, payload: Any, headers: tuple = ()) -> tuple[int, bytes, tuple]:
    return status, json.dumps(payload, sort_keys=True, separators=(",", ":")).encode(), headers


class _Arrival(io.RawIOBase):
    """Reads a socket until a deadline for the whole request: one byte a second must not extend it."""

    def __init__(self, sock: socket.socket, seconds: float) -> None:
        """Give each request ``seconds``; :meth:`restart` starts the next one."""
        self._sock, self._seconds = sock, seconds
        self.restart()

    def restart(self) -> None:
        """Wait that long for the first byte of the next request; its own time starts with that byte."""
        self._idle, self._until = True, time.monotonic() + self._seconds

    def readable(self) -> bool:
        return True

    def readinto(self, buffer) -> int:
        left = self._until - time.monotonic()
        if left <= 0:
            raise TimeoutError("the request did not arrive in time")
        self._sock.settimeout(left)
        try:
            size = self._sock.recv_into(buffer)
        finally:
            self._sock.settimeout(self._seconds)  # what a write of the answer may take
        if self._idle:
            self._idle, self._until = False, time.monotonic() + self._seconds
        return size


def _parse(raw: bytes) -> dict:
    """The body as a JSON object (an empty body is an empty object)."""
    try:
        body = json.loads(raw or b"{}")
        json.dumps(body, ensure_ascii=False).encode()  # refuses half of a surrogate pair, which is not text
    except (ValueError, RecursionError):  # RecursionError: thousands of nested brackets
        raise ValueError("body is not valid JSON") from None
    if not isinstance(body, dict):
        raise ValueError("body must be a JSON object")
    return body


def _make_handler(service: Service, request_timeout_s: float) -> type[BaseHTTPRequestHandler]:
    """Build a handler class bound to ``service`` (http.server wants a class)."""
    ids = itertools.count(1)
    id_lock = threading.Lock()
    catalog = service.catalog

    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"
        # Headers and body go out in two writes; with Nagle's algorithm on, the body then
        # waits for the client's delayed ACK (about 40 ms on Linux) on every keep-alive request.
        disable_nagle_algorithm = True
        timeout = request_timeout_s

        def setup(self) -> None:
            super().setup()
            self.rfile.close()
            self._arrival = _Arrival(self.connection, request_timeout_s)
            self.rfile = io.BufferedReader(self._arrival)

        def handle_one_request(self) -> None:
            self.headers = {}  # those of the previous request on this connection must not leak into this one
            self._arrival.restart()
            super().handle_one_request()

        def _request_id(self) -> str:
            given = self.headers.get("X-Request-ID", "")
            if _REQUEST_ID.fullmatch(given):
                return given
            with id_lock:
                return f"req-{next(ids):06d}"

        def _body(self) -> bytes:
            """Read the body by its Content-Length, or refuse it."""
            if self.request_version == "HTTP/0.9":  # "GET /path" and nothing else: no headers, no body
                return b""
            if self.headers.defects or self.headers.get_payload():
                # A line without a colon, "Content-Length : 5" or a bare carriage return can end the headers early
                # for the parser: the length after it is lost, and the body would be taken for the next request.
                raise Refused(400, "invalid_request", "a header line is malformed")
            lengths = set(self.headers.get_all("Content-Length", []))
            if self.headers.get("Transfer-Encoding") is not None or (not lengths and self.command in ("POST", "PUT")):
                raise Refused(411, "length_required", "send the body with a Content-Length, not in chunks")
            length = (lengths.pop() if lengths else "0").strip()
            if lengths or not _NUMBER.fullmatch(length):
                raise Refused(400, "invalid_request", "Content-Length must be one number, 0 or more")
            if int(length) > MAX_BODY_BYTES:
                raise Refused(413, "body_too_large", f"a body may have at most {MAX_BODY_BYTES} bytes")
            try:
                raw = self.rfile.read(int(length))
            except TimeoutError:
                raise Refused(408, "request_timeout",
                              f"the body did not arrive within {request_timeout_s:g} s") from None
            if len(raw) < int(length):
                raise Refused(400, "invalid_request", "the body ended before its Content-Length")
            return raw

        def _get_product(self, pid: str, query: dict, fields: dict) -> tuple[int, bytes, tuple]:
            policy = query.get("consistency", ["eventual"])[0]
            if policy not in POLICIES:
                raise ValueError(f"consistency must be one of {', '.join(POLICIES)}")
            raw_lsn = self.headers.get("X-Min-LSN", "0") or "0"
            if not _NUMBER.fullmatch(raw_lsn):
                raise ValueError("X-Min-LSN must be a non-negative integer")
            product, source, lsn, latest = catalog.read_product(pid, policy, int(raw_lsn),
                                                                self.headers.get("X-Session", ""))
            kind = "replica" if source.startswith("replica") else source
            service.m_reads.inc(source=kind)
            if lsn < latest:  # also a 404 from a replica that has not seen a new product yet
                service.m_stale.inc(source=kind)
            fields.update(source=source, lsn=lsn, consistency=policy)
            if product is None:
                return _json(404, {"error": "unknown_product"})
            return _json(200, product, (("X-Read-Source", source), ("X-LSN", str(lsn))))

        def _put_product(self, pid: str, body: dict, fields: dict) -> tuple[int, bytes, tuple]:
            for label in ("price_cents", *(["stock"] if "stock" in body else [])):
                value = body.get(label)
                if not isinstance(value, int) or isinstance(value, bool) or value < 0:
                    raise ValueError(f"{label} must be a non-negative integer")
            name = body.get("name")
            if "name" in body and not (isinstance(name, str) and 0 < len(name) <= MAX_NAME_CHARS):
                raise ValueError(f"name must be a text of 1 to {MAX_NAME_CHARS} characters")
            product, lsn = catalog.edit_product(pid, body["price_cents"], name, body.get("stock"))
            fields.update(lsn=lsn)
            return _json(200, {"product": product, "lsn": lsn}, (("X-LSN", str(lsn)),))

        def _post_order(self, body: dict, fields: dict) -> tuple[int, bytes, tuple]:
            items = body.get("items")
            if not isinstance(items, list) or not items or len(items) > 50:
                raise ValueError("items must be a list of 1 to 50 {product_id, qty}")
            parsed = []
            for item in items:
                pid, qty = (item.get("product_id"), item.get("qty")) if isinstance(item, dict) else (None, None)
                if not isinstance(pid, str) or not _PRODUCT_ID.fullmatch(pid):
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

        def _route(self, method: str, parts: list[str], query: dict, raw_body: bytes,
                   fields: dict) -> tuple[str, tuple]:
            if parts in (["health"], ["metrics"], ["plan"]) and method != "GET":
                return f"/{parts[0]}", _json(405, {"error": "method not allowed"})
            if parts == ["health"]:
                return "/health", _json(200, {"status": "ok"})
            if parts == ["metrics"]:
                return "/metrics", (200, service.expose().encode(), ())
            if parts == ["plan"]:
                raw = query.get("rps", [""])[0]
                if not _NUMBER.fullmatch(raw) or not 0 < int(raw) <= 10_000_000:
                    raise ValueError("rps must be an integer from 1 to 10,000,000")
                return "/plan", _json(200, advise(int(raw)))
            if parts == ["orders"]:
                return "/orders", (self._post_order(_parse(raw_body), fields) if method == "POST"
                                   else _json(405, {"error": "method not allowed"}))
            if len(parts) == 2 and parts[0] == "products":
                if not _PRODUCT_ID.fullmatch(parts[1]):
                    return "/products/{id}", _json(400, {"error": "invalid_request", "message": "bad product id"})
                if method == "GET":
                    return "/products/{id}", self._get_product(parts[1], query, fields)
                if method == "PUT":
                    return "/products/{id}", self._put_product(parts[1], _parse(raw_body), fields)
                return "/products/{id}", _json(405, {"error": "method not allowed"})
            return "unknown", _json(404, {"error": "unknown route"})

        @staticmethod
        def _route_of(parts: list[str]) -> str:
            """The metric label of a request that ended in an exception."""
            return {"orders": "/orders", "products": "/products/{id}", "plan": "/plan"}.get(
                parts[0] if parts else "", "unknown")

        def _handle(self, method: str) -> None:
            started = time.perf_counter()
            request_id = self._request_id()
            fields: dict = {"path": self.path.partition("?")[0]}
            parts: list[str] = []
            route, unread = "unknown", False
            try:
                raw_body = self._body()  # before anything can be answered: unread bytes would become the next request
                url = urlsplit(self.path)  # refuses a target such as http://[x with a ValueError
                parts = [unquote(p) for p in url.path.strip("/").split("/") if p]
                route, answer = self._route(method, parts, parse_qs(url.query), raw_body, fields)
            except Refused as err:
                answer, unread = _json(err.status, {"error": err.error, "message": str(err)}), True
            except ValueError as err:
                answer = _json(400, {"error": "invalid_request", "message": str(err)})
                route = self._route_of(parts)
            except Exception as err:  # noqa: BLE001 - answer and log a bug instead of dropping the connection
                log_event(LOGGER, "handler_error", request_id, error=repr(err))
                answer = _json(500, {"error": "internal_error", "message": "unexpected error, see the server log"})
                route = self._route_of(parts)
            self._answer(method, route, answer, request_id, started, fields, unread)

        def _answer(self, method: str, route: str, answer: tuple[int, bytes, tuple], request_id: str, started: float,
                    fields: dict, unread: bool) -> None:
            """Count, log and send one answer; ``unread`` closes the connection after it."""
            status, body, headers = answer
            duration = time.perf_counter() - started
            # Count before sending: once a client holds its response, the request is already in /metrics.
            service.m_requests.inc(method=method, route=route, status=str(status))
            service.m_latency.observe(duration)
            log_event(LOGGER, "http_request", request_id, method=method, route=route, status=status,
                      duration_ms=round(duration * 1000, 3), **fields)
            self.send_response(status)
            self.send_header("Content-Type", "text/plain; version=0.0.4; charset=utf-8" if route == "/metrics"
                             and status == 200 else "application/json")
            self.send_header("Content-Length", str(len(body)))
            self.send_header("X-Request-ID", request_id)
            for name, value in headers:
                self.send_header(name, value)
            if unread or self.close_connection:
                self.send_header("Connection", "close")
            self.end_headers()
            if self.command != "HEAD":  # an answer to HEAD has headers only
                self.wfile.write(body)
            if unread:
                self._discard()

        def _discard(self) -> None:
            """Read away (bounded) what the client still sends: closing on unread bytes would erase the answer."""
            left, until = MAX_DISCARD_BYTES, time.monotonic() + 1.0
            try:
                self.connection.shutdown(socket.SHUT_WR)
                while left > 0 and (wait := until - time.monotonic()) > 0:
                    self.connection.settimeout(wait)
                    chunk = self.connection.recv(65536)
                    if not chunk:
                        return
                    left -= len(chunk)
            except OSError:  # the client is gone, or silent for the whole second
                return

        def send_error(self, code: int, message: str | None = None, explain: str | None = None) -> None:
            """What http.server refuses by itself (a malformed request line, an unknown method), in our own shape."""
            if self.request_version == "HTTP/0.9":  # its value until the request line is parsed: no headers
                self.request_version = self.protocol_version
            method = self.command if self.command in KNOWN_METHODS else "other"  # a metric label from a fixed set
            error = "not_implemented" if code == 501 else "invalid_request"
            self._answer(method, "unknown", _json(int(code), {"error": error, "message": message or error}),
                         self._request_id(), time.perf_counter(), {}, unread=True)

        def do_GET(self) -> None:  # noqa: N802 - name fixed by http.server
            self._handle("GET")

        def do_POST(self) -> None:  # noqa: N802
            self._handle("POST")

        def do_PUT(self) -> None:  # noqa: N802
            self._handle("PUT")

        def _no_route_has_it(self) -> None:
            self._handle(self.command)  # 405 where the path exists, 404 where it does not

        do_DELETE = do_HEAD = do_PATCH = do_OPTIONS = _no_route_has_it  # noqa: N815

        def log_message(self, format: str, *args: Any) -> None:  # noqa: A002
            """Silence the default access log: the structured line above replaces it."""

    return Handler


class _Server(ThreadingHTTPServer):
    """A threading server that logs a handler crash as one JSON line instead of a traceback."""

    daemon_threads = True

    def handle_error(self, request: Any, client_address: Any) -> None:
        """Called by socketserver when a handler raised; the connection is then closed."""
        log_event(LOGGER, "handler_crashed", None, error=repr(sys.exc_info()[1]))


def make_server(service: Service, host: str = "127.0.0.1", port: int = 0,
                request_timeout_s: float = REQUEST_TIMEOUT_S) -> ThreadingHTTPServer:
    """Create (not start) a server; ``port=0`` picks a free port."""
    return _Server((host, port), _make_handler(service, request_timeout_s))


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
