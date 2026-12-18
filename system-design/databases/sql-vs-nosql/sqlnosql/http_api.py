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
  returned), 409 ``out_of_stock``, 404 ``not_found``, 400 invalid
* ``POST /reviews`` body ``{"user_id", "product_id", "rating"}``: 201
* ``GET /health``, ``GET /metrics`` (Prometheus text format 0.0.4)

Every answer carries ``"cost"`` (round trips, items read and written,
``two_phase_write`` when the writes went through a multi-item transaction
protocol billed at twice the write cost, ``scatter`` for a read with no
partition key, and the modelled latency) and the headers
``X-Model``, ``X-Round-Trips`` and ``X-Items-Read``. Every response carries an
``X-Request-ID`` (the caller's, if short and plain, otherwise ``req-000001``
...) and every request writes one JSON log line with it.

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
from urllib.parse import parse_qs, unquote, urlsplit

from sqlnosql.cost import StoreError
from sqlnosql.domain import CATEGORIES
from sqlnosql.metrics import log_event
from sqlnosql.models import MODELS
from sqlnosql.service import ShopService

#: Port used by ``make run`` and ``make run-all`` (assigned to this lesson).
DEFAULT_PORT = 18117

LOGGER = logging.getLogger("sqlnosql.http")

_REQUEST_ID = re.compile(r"^[A-Za-z0-9._-]{1,64}$")
_ID = re.compile(r"^[a-z][a-z0-9]{1,15}$")
_KEY = re.compile(r"^[A-Za-z0-9._:-]{1,128}$")
_STATUS = {"out_of_stock": 409, "not_found": 404}


def _dump(payload: Any) -> bytes:
    return json.dumps(payload, sort_keys=True, separators=(",", ":")).encode()


class BadRequest(Exception):
    """A 400 with an error code."""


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
            for name, value in headers:
                self.send_header(name, value)
            self.end_headers()
            self.wfile.write(body)

        def _read(self, route: str, model: str, op: str, *args) -> tuple[str, int, bytes, list]:
            if model == "all":
                return route, 200, _dump({"model": "all", **service.compare(op, *args)}), [("X-Model", "all")]
            result, cost = service.call(model, op, *args)
            return route, 200, _dump({"model": model, "result": result, "cost": cost.view()}), \
                [("X-Model", model), ("X-Round-Trips", str(cost.round_trips)), ("X-Items-Read", str(cost.reads))]

        def _route(self, method: str, parts: list[str], query: dict, body: bytes) -> tuple[str, int, bytes, list]:
            if method == "GET" and parts == ["health"]:
                return "/health", 200, _dump({"status": "ok", "models": list(MODELS)}), []
            if method == "GET" and parts == ["metrics"]:
                service.refresh_metrics()
                return "/metrics", 200, service.registry.expose().encode(), []
            model = query.get("model", ["sql"])[0]
            reads = {"GET"}
            if model not in MODELS and not (model == "all" and method in reads):
                raise BadRequest("invalid_model")
            if method == "GET" and len(parts) == 3 and parts[0] == "users" and parts[2] == "orders":
                route = "/users/{user}/orders"
                if not _ID.match(parts[1]):
                    raise BadRequest("invalid_user")
                return self._read(route, model, "order_history", parts[1], _int(query, "limit", 5, 1, 100))
            if method == "GET" and len(parts) == 2 and parts[0] == "products":
                if not _ID.match(parts[1]):
                    raise BadRequest("invalid_product")
                return self._read("/products/{product}", model, "product_page", parts[1])
            if method == "GET" and len(parts) == 3 and parts[0] == "products" and parts[2] == "also-bought":
                if not _ID.match(parts[1]):
                    raise BadRequest("invalid_product")
                return self._read("/products/{product}/also-bought", model, "also_bought", parts[1],
                                  _int(query, "n", 5, 1, 50))
            if method == "GET" and len(parts) == 3 and parts[0] == "categories" and parts[2] == "top-sellers":
                if parts[1] not in CATEGORIES:
                    raise BadRequest("invalid_category")
                return self._read("/categories/{category}/top-sellers", model, "top_sellers", parts[1],
                                  _int(query, "n", 5, 1, 50))
            if method == "GET" and parts == ["reports", "revenue"]:
                return self._read("/reports/revenue", model, "revenue_report")
            if method == "POST" and parts == ["orders"]:
                return self._order(model, body)
            if method == "POST" and parts == ["reviews"]:
                return self._review(model, body)
            known = parts[:1] in (["users"], ["products"], ["categories"], ["reports"], ["orders"], ["reviews"])
            return ("unknown", 405 if known else 404,
                    _dump({"error": "method not allowed" if known else "unknown route"}), [])

        def _json(self, body: bytes) -> dict:
            try:
                data = json.loads(body or b"null")
            except ValueError as exc:
                raise BadRequest("invalid_json") from exc
            if not isinstance(data, dict):
                raise BadRequest("invalid_json")
            return data

        def _order(self, model: str, body: bytes) -> tuple[str, int, bytes, list]:
            data = self._json(body)
            user, raw = data.get("user_id"), data.get("items")
            if not isinstance(user, str) or not _ID.match(user):
                raise BadRequest("invalid_user")
            if not isinstance(raw, list):
                raise BadRequest("invalid_items")
            items = []
            for it in raw:
                if not (isinstance(it, dict) and isinstance(it.get("product_id"), str) and _ID.match(it["product_id"])
                        and isinstance(it.get("qty"), int) and not isinstance(it.get("qty"), bool)):
                    raise BadRequest("invalid_items")
                items.append((it["product_id"], it["qty"]))
            key = self.headers.get("Idempotency-Key")
            if key is not None and not _KEY.match(key):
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
            if not (isinstance(user, str) and _ID.match(user) and isinstance(product, str) and _ID.match(product)):
                raise BadRequest("invalid_ids")
            if not isinstance(rating, int) or isinstance(rating, bool) or not 1 <= rating <= 5:
                raise BadRequest("invalid_rating")
            result, cost = service.call(model, "add_review", service.new_review_id(model), user, product, rating,
                                        int(service.clock.now_ms()))
            return "/reviews", 201, _dump({"model": model, "result": result, "cost": cost.view()}), \
                [("X-Model", model), ("X-Round-Trips", str(cost.round_trips)), ("X-Items-Read", str(cost.reads))]

        def _handle(self, method: str) -> None:
            started = time.perf_counter()
            given = self.headers.get("X-Request-ID", "")
            if _REQUEST_ID.match(given):
                request_id = given
            else:
                with id_lock:
                    request_id = f"req-{next(ids):06d}"
            length = int(self.headers.get("Content-Length", "0") or 0)
            body = self.rfile.read(length) if length else b""
            url = urlsplit(self.path)
            parts = [unquote(p) for p in url.path.strip("/").split("/") if p]
            query = parse_qs(url.query)
            model = query.get("model", ["sql"])[0] if parts not in (["health"], ["metrics"]) else ""
            model_label = model if model in (*MODELS, "all") else "invalid"
            try:
                route, status, out, headers = self._route(method, parts, query, body)
            except BadRequest as exc:
                route, status, out, headers = self._guess_route(parts), 400, _dump({"error": str(exc)}), []
            except StoreError as exc:
                route, status = self._guess_route(parts), _STATUS.get(exc.code, 500)
                out, headers = _dump({"error": exc.code, "message": str(exc), "model": model}), []
            self._send(status, out, route, model_label, started, request_id, headers)

        @staticmethod
        def _guess_route(parts: list[str]) -> str:
            if parts[:1] == ["users"]:
                return "/users/{user}/orders"
            if parts[:1] == ["products"]:
                return "/products/{product}/also-bought" if parts[2:3] == ["also-bought"] else "/products/{product}"
            if parts[:1] == ["categories"]:
                return "/categories/{category}/top-sellers"
            if parts in (["orders"], ["reviews"], ["reports", "revenue"]):
                return "/" + "/".join(parts)
            return "unknown"

        def do_GET(self) -> None:  # noqa: N802 - name fixed by http.server
            self._handle("GET")

        def do_POST(self) -> None:  # noqa: N802
            self._handle("POST")

        def do_PUT(self) -> None:  # noqa: N802
            self._handle("PUT")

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
