"""HTTP front end for :class:`~stores.service.StoresService`.

Routes (JSON in and out, except ``/metrics``):

* ``POST /write``  body ``{"series": [{"labels": {"__name__": "m", ...}, "samples": [[t_ms, value], ...]}]}``
  -> 200 ``{"accepted", "out_of_order", "duplicates", "rejected": {reason: n}}``;
  429 when every sample was refused by the series limit (a cardinality explosion);
  400 on a malformed body or labels.
* ``GET /query?q=<expr>[&time=<ms>]``  instant query, or ``&start=&end=&step=`` (ms) for a
  range query (the tier, raw, 1m or 1h, is chosen from the age and the step) -> 200 Prometheus-style
  ``{"status": "success", "data": {"resultType", "result"}, "tier", "stats"}``; 400 parse error;
  422 when the query hits a limit or asks a rollup tier for a percentile.
* ``POST /docs[?refresh=true|wait_for]``  body ``{"id", "title", "body", "routing"?, "version"?}``
  -> 201 created, 200 updated or noop (same external version again), 409 conflict or stale
  (an older external version arriving late); the answer says when the write becomes searchable.
* ``GET /docs/<id>[?routing=]``  real-time get (sees writes not yet refreshed) -> 200 or 404.
* ``DELETE /docs/<id>[?routing=&refresh=]``  -> 200 deleted or 404.
* ``GET /search?q=<text>[&k=10&mode=query_then_fetch|dfs_query_then_fetch&preference=&operator=or|and
  &allow_partial=true]`` -> 200 hits, total, ``_shards`` (failed shards are reported, not hidden);
  503 when shards failed and ``allow_partial=false``.
* ``POST /refresh`` -> 200 (make every write searchable now).
* ``GET /health`` -> ``{"status": "ok", ...}``;  ``GET /metrics`` -> Prometheus text format.

Every response carries an ``X-Request-ID`` (the caller's, if it is short and
plain, otherwise a new ``req-000001``) and every request writes one JSON log
line with it, the route and the status.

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

from stores.clock import SystemClock
from stores.metrics import log_event
from stores.searchcluster import MODES, PartialResultsError
from stores.service import Config, StoresService
from stores.tsdb import QueryLimitError
from stores.tsquery import QueryError

#: Port used by ``make run`` and ``make run-all`` (assigned to this lesson).
DEFAULT_PORT = 18120

LOGGER = logging.getLogger("stores.http")

_REQUEST_ID = re.compile(r"^[A-Za-z0-9._-]{1,64}$")
_DOC_ID = re.compile(r"^[A-Za-z0-9._:-]{1,128}$")
MAX_BODY = 8 * 1024 * 1024


def _dump(payload: Any) -> bytes:
    return json.dumps(payload, sort_keys=True, separators=(",", ":")).encode()


def _err(code: str, message: str) -> bytes:
    return _dump({"error": code, "message": message})


def _int(query: dict, name: str, default: int | None = None) -> int | None:
    raw = query.get(name, [None])[0]
    if raw is None or raw == "":
        return default
    return int(raw)


def _make_handler(service: StoresService) -> type[BaseHTTPRequestHandler]:
    """Build a handler class bound to ``service`` (http.server wants a class)."""
    ids = itertools.count(1)
    id_lock = threading.Lock()

    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"
        # Headers and body go out in two writes; with Nagle's algorithm on, the
        # body then waits for the client's delayed ACK (about 40 ms on Linux)
        # on every keep-alive request. TCP_NODELAY removes that stall.
        disable_nagle_algorithm = True

        def _send(self, status: int, body: bytes, route: str, started: float, request_id: str,
                  extra: dict) -> None:
            # Count before sending: once a client holds its response, the request is already in /metrics.
            duration = time.perf_counter() - started
            service.m_requests.inc(method=self.command, route=route, status=str(status))
            service.m_http_latency.observe(duration)
            log_event(LOGGER, "http_request", request_id, method=self.command, route=route, path=self.path[:200],
                      status=status, duration_ms=round(duration * 1000, 3), **extra)
            self.send_response(status)
            self.send_header("Content-Type", "text/plain; version=0.0.4; charset=utf-8" if route == "/metrics"
                             else "application/json")
            self.send_header("Content-Length", str(len(body)))
            self.send_header("X-Request-ID", request_id)
            self.end_headers()
            self.wfile.write(body)

        def _body(self, raw: bytes) -> Any:
            if not raw:
                raise ValueError("a JSON body is required")
            return json.loads(raw)

        def _route(self, method: str, parts: list[str], query: dict, raw: bytes) -> tuple[str, int, bytes, dict]:
            """Returns ``(route, status, body, extra log fields)``."""
            if method == "GET" and parts == ["health"]:
                return "/health", 200, _dump(service.status()), {}
            if method == "GET" and parts == ["metrics"]:
                return "/metrics", 200, service.registry.expose().encode(), {}
            if parts == ["write"]:
                if method != "POST":
                    return "/write", 405, _err("method_not_allowed", "use POST"), {}
                try:
                    payload = self._body(raw)
                    series = payload["series"]
                    if not isinstance(series, list):
                        raise ValueError("series must be a list")
                    out = service.write(series)
                except (ValueError, KeyError, TypeError) as e:
                    return "/write", 400, _err("bad_request", str(e)), {}
                sent = out["accepted"] + out["duplicates"] + sum(out["rejected"].values())
                status = 429 if sent and out["rejected"]["series_limit"] == sent else 200
                return "/write", status, _dump(out), {"accepted": out["accepted"]}
            if parts == ["query"]:
                if method != "GET":
                    return "/query", 405, _err("method_not_allowed", "use GET"), {}
                q = query.get("q", [""])[0]
                try:
                    start = _int(query, "start")
                    if start is not None:
                        end, step = _int(query, "end"), _int(query, "step")
                        if end is None or step is None:
                            raise QueryError("a range query needs start, end and step")
                        out = service.query(q, start=start, end=end, step=step)
                    else:
                        out = service.query(q, time_ms=_int(query, "time"))
                except QueryLimitError as e:
                    return "/query", 422, _err("query_limit", str(e)), {}
                except QueryError as e:
                    code = 422 if "roll up" in str(e) else 400
                    return "/query", code, _err("bad_query", str(e)), {}
                except ValueError as e:
                    return "/query", 400, _err("bad_query", str(e)), {}
                return "/query", 200, _dump(out), {"series": out["stats"]["series"], "tier": out["tier"]}
            if parts == ["docs"]:
                if method != "POST":
                    return "/docs", 405, _err("method_not_allowed", "use POST"), {}
                refresh = query.get("refresh", [None])[0]
                if refresh not in (None, "true", "false", "wait_for"):
                    return "/docs", 400, _err("bad_request", "refresh is true, false or wait_for"), {}
                try:
                    doc = self._body(raw)
                    if not isinstance(doc, dict) or not _DOC_ID.match(str(doc.get("id", ""))):
                        raise ValueError("id must be 1 to 128 of letters, digits and . _ : -")
                    out = service.index_doc(doc, None if refresh == "false" else refresh)
                except (ValueError, TypeError) as e:
                    return "/docs", 400, _err("bad_request", str(e)), {}
                status = {"created": 201, "updated": 200, "noop": 200, "conflict": 409, "stale": 409,
                          "unavailable": 503}[out["result"]]
                return "/docs", status, _dump(out), {"doc_id": out["_id"], "result": out["result"]}
            if len(parts) == 2 and parts[0] == "docs":
                route = "/docs/{id}"
                doc_id = parts[1]
                if not _DOC_ID.match(doc_id):
                    return route, 400, _err("bad_request", "invalid id"), {}
                routing = query.get("routing", [None])[0]
                if method == "GET":
                    hit = service.get_doc(doc_id, routing)
                    if hit is None:
                        return route, 404, _err("not_found", doc_id), {"doc_id": doc_id}
                    return route, 200, _dump(hit), {"doc_id": doc_id}
                if method == "DELETE":
                    refresh = query.get("refresh", [None])[0]
                    out = service.delete_doc(doc_id, routing, refresh if refresh == "true" else None)
                    return route, 200 if out["result"] == "deleted" else 404, _dump(out), {"doc_id": doc_id}
                return route, 405, _err("method_not_allowed", "use GET or DELETE"), {}
            if parts == ["search"]:
                if method != "GET":
                    return "/search", 405, _err("method_not_allowed", "use GET"), {}
                q = query.get("q", [""])[0]
                mode = query.get("mode", ["query_then_fetch"])[0]
                operator = query.get("operator", ["or"])[0]
                allow = query.get("allow_partial", ["true"])[0] != "false"
                try:
                    k = _int(query, "k", 10)
                    if not q or mode not in MODES or operator not in ("or", "and") or not 1 <= k <= 1_000:
                        raise ValueError("need q, mode in " + "|".join(MODES) + ", operator or|and, 1 <= k <= 1000")
                    out = service.search(q, k, mode, query.get("preference", [None])[0], operator, allow)
                except ValueError as e:
                    return "/search", 400, _err("bad_request", str(e)), {}
                except PartialResultsError as e:
                    return "/search", 503, _err("shards_failed", str(e)), {}
                return "/search", 200, _dump(out), {"hits": len(out["hits"]), "total": out["total"],
                                                    "shards_failed": out["_shards"]["failed"]}
            if parts == ["refresh"]:
                if method != "POST":
                    return "/refresh", 405, _err("method_not_allowed", "use POST"), {}
                return "/refresh", 200, _dump(service.refresh()), {}
            return "unknown", 404, _err("not_found", "unknown route"), {}

        def _handle(self, method: str) -> None:
            started = time.perf_counter()
            given = self.headers.get("X-Request-ID", "")
            if _REQUEST_ID.match(given):
                request_id = given
            else:
                with id_lock:
                    request_id = f"req-{next(ids):06d}"
            length = int(self.headers.get("Content-Length", "0") or 0)
            if length > MAX_BODY:
                self.close_connection = True
                self._send(413, _err("too_large", "body above 8 MB"), "unknown", started, request_id, {})
                return
            raw = self.rfile.read(length) if length else b""
            url = urlsplit(self.path)
            parts = [unquote(p) for p in url.path.strip("/").split("/") if p]
            try:
                route, status, body, extra = self._route(method, parts, parse_qs(url.query), raw)
            except json.JSONDecodeError as e:
                route, status, body, extra = "/" + (parts[0] if parts else ""), 400, _err("bad_json", str(e)), {}
            self._send(status, body, route, started, request_id, extra)

        def do_GET(self) -> None:  # noqa: N802 - name fixed by http.server
            self._handle("GET")

        def do_POST(self) -> None:  # noqa: N802
            self._handle("POST")

        def do_DELETE(self) -> None:  # noqa: N802
            self._handle("DELETE")

        def do_PUT(self) -> None:  # noqa: N802
            self._handle("PUT")

        def log_message(self, format: str, *args: Any) -> None:  # noqa: A002
            """Silence the default access log: the structured line above replaces it."""

    return Handler


def make_server(service: StoresService, host: str = "127.0.0.1", port: int = 0) -> ThreadingHTTPServer:
    """Create (not start) a server; ``port=0`` picks a free port."""
    server = ThreadingHTTPServer((host, port), _make_handler(service))
    server.daemon_threads = True
    return server


def serve_in_background(server: ThreadingHTTPServer, poll_interval: float = 0.05) -> threading.Thread:
    """Run ``serve_forever`` on a daemon thread; a short poll keeps shutdown fast."""
    thread = threading.Thread(target=server.serve_forever, kwargs={"poll_interval": poll_interval}, daemon=True)
    thread.start()
    return thread


def demo_service() -> StoresService:
    """What ``make run`` serves: 4 TSDB shards by series hash, 4 search shards with 1 replica, 1 s refresh."""
    return StoresService(SystemClock(), Config())


if __name__ == "__main__":  # pragma: no cover - manual demo
    logging.basicConfig(level=logging.INFO, format="%(message)s")
    srv = make_server(demo_service(), port=DEFAULT_PORT)
    print(f"serving on http://127.0.0.1:{DEFAULT_PORT}: POST /write, GET /query, POST /docs, GET|DELETE /docs/<id>, "
          "GET /search, POST /refresh, /health, /metrics  (Ctrl-C to stop)", flush=True)
    srv.serve_forever()
