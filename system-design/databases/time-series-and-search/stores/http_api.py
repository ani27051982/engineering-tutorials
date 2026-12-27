"""HTTP front end for :class:`~stores.service.StoresService`.

Routes (JSON in and out, except ``/metrics``):

* ``POST /write``  body ``{"series": [{"labels": {"__name__": "m", ...}, "samples": [[t_ms, value], ...]}]}``
  -> 200 ``{"accepted", "out_of_order", "duplicates", "rejected": {reason: n}}``;
  429 when every sample was refused by the series limit (a cardinality explosion);
  400 on a malformed body or labels (then nothing of the request is stored).
* ``GET /query?q=<expr>[&time=<ms>]``  instant query, or ``&start=&end=&step=`` (ms) for a
  range query (the tier, raw, 1m or 1h, is chosen from the age, the step and the query's window) -> 200 Prometheus-style
  ``{"status": "success", "data": {"resultType", "result"}, "tier", "stats"}``; 400 parse error;
  422 when the query hits a limit or asks a rollup tier for a percentile.
* ``POST /docs[?refresh=true|wait_for]``  body ``{"id", "title", "body", "routing"?, "version"? | "if_version"?}``
  -> 201 created, 200 updated or noop (same external version again), 409 conflict (another ``if_version``, or
  the same external version with another text) or stale (an older external version arriving late),
  503 when the primary is down; the answer says when the write becomes searchable.
* ``GET /docs/<id>[?routing=]``  real-time get (sees writes not yet refreshed) -> 200, 404, or 503 (no copy up).
* ``DELETE /docs/<id>[?routing=&refresh=true|wait_for]``  -> 200 deleted, 404, or 503 (primary down).
* ``GET /search?q=<text>[&k=10&mode=query_then_fetch|dfs_query_then_fetch&preference=&operator=or|and
  &allow_partial=true&routing=]`` -> 200 hits, total, ``_shards`` (failed shards are reported, not hidden);
  503 when shards failed and ``allow_partial=false``.
* ``POST /refresh`` -> 200 (make every write searchable now).
* ``GET /health`` -> ``{"status": "ok", ...}``;  ``GET /metrics`` -> Prometheus text format.

Every response carries an ``X-Request-ID`` (the caller's, if it is short and
plain, otherwise a new ``req-000001``) and every request writes one JSON log
line with it, the route and the status, requests that cannot be parsed included.

A request that does not arrive within :data:`REQUEST_TIMEOUT_S`, has no usable
``Content-Length``, has a broken header line or is too large is refused, and its connection is closed:
the unread rest of its body must not be taken for the next request.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import itertools
import json
import logging
import re
import socket
import threading
import time
import traceback
from email.errors import FirstHeaderLineIsContinuationDefect, MissingHeaderBodySeparatorDefect
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any
from urllib.parse import parse_qs, unquote, urlsplit

from stores.clock import SystemClock
from stores.metrics import log_event
from stores.searchcluster import MODES, PartialResultsError, ShardUnavailableError
from stores.service import Config, StoresService
from stores.tsdb import QueryLimitError
from stores.tsquery import QueryError

#: Port used by ``make run`` and ``make run-all`` (assigned to this lesson).
DEFAULT_PORT = 18120

LOGGER = logging.getLogger("stores.http")

_REQUEST_ID = re.compile(r"[A-Za-z0-9._-]{1,64}")
_DOC_ID = re.compile(r"[A-Za-z0-9._:-]{1,128}")
#: Header lines at which Python's parser stops or which it skips: what they, or the lines after them, say is lost.
#: (Its other "defects" are mostly about multipart bodies, which it does not see here.)
_BROKEN_HEADERS = (MissingHeaderBodySeparatorDefect, FirstHeaderLineIsContinuationDefect)
MAX_BODY = 8 * 1024 * 1024
#: Seconds of silence after which a connection is closed, and the time a whole body may take.
REQUEST_TIMEOUT_S = 10.0
#: Methods that may become a metric label; any other word a client sends is counted as "other".
METHODS = ("GET", "POST", "DELETE", "PUT", "HEAD", "PATCH", "OPTIONS")


def _dump(payload: Any) -> bytes:
    return json.dumps(payload, sort_keys=True, separators=(",", ":")).encode()


def _err(code: str, message: str) -> bytes:
    return _dump({"error": code, "message": message})


def _int(query: dict, name: str, default: int | None = None) -> int | None:
    raw = query.get(name, [None])[0]
    if raw is None or raw == "":
        return default
    return int(raw)


class _Refused(Exception):
    """A request that is answered with an error before its route is looked at; the connection is closed."""

    def __init__(self, status: int, code: str, message: str) -> None:
        super().__init__(message)
        self.status, self.code = status, code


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
        timeout = REQUEST_TIMEOUT_S

        def _send(self, status: int, body: bytes, route: str, started: float, request_id: str,
                  extra: dict, path: str) -> None:
            # Count before sending: once a client holds its response, the request is already in /metrics.
            duration = time.perf_counter() - started
            method = self.command if self.command in METHODS else "other"
            service.m_requests.inc(method=method, route=route, status=str(status))
            service.m_http_latency.observe(duration)
            log_event(LOGGER, "http_request", request_id, method=method, route=route, path=path[:200],
                      status=status, duration_ms=round(duration * 1000, 3), **extra)
            try:
                self.send_response(status)
                self.send_header("Content-Type", "text/plain; version=0.0.4; charset=utf-8"
                                 if route == "/metrics" and status == 200 else "application/json")
                self.send_header("Content-Length", str(len(body)))
                self.send_header("X-Request-ID", request_id)
                if self.close_connection:
                    self.send_header("Connection", "close")
                self.end_headers()
                if self.command != "HEAD":
                    self.wfile.write(body)
            except OSError:  # the client went away (or stopped reading): nothing left to tell it
                self.close_connection = True

        def _request_id(self) -> str:
            headers = getattr(self, "headers", None)
            given = headers.get("X-Request-ID", "") if headers else ""
            if _REQUEST_ID.fullmatch(given):
                return given
            with id_lock:
                return f"req-{next(ids):06d}"

        def send_error(self, code: int, message: str | None = None, explain: str | None = None) -> None:
            """What http.server calls for a request it cannot parse: our error shape, not its HTML page."""
            self.close_connection = True
            self.headers = None  # those of an earlier request on this connection, if any
            self.request_version = self.protocol_version  # else an unreadable line gets no status line (HTTP/0.9)
            self._send(int(code), _err("bad_request", message or "cannot parse the request"), "unknown",
                       time.perf_counter(), self._request_id(), {}, "")

        def _read(self) -> bytes:
            """The request's body, or :class:`_Refused` when its length is not usable or it does not arrive."""
            # "Content-Length : 5", a line without a colon or a bare carriage return can end the headers early for the
            # parser (what is left becomes the payload): there may be a body that we do not know of.
            if getattr(self.headers, "get_payload", str)() or any(
                    isinstance(defect, _BROKEN_HEADERS) for defect in getattr(self.headers, "defects", ())):
                raise _Refused(400, "bad_headers", "a header line is not of the form 'Name: value'")
            if self.headers.get("Transfer-Encoding"):
                raise _Refused(411, "length_required", "send a Content-Length instead of Transfer-Encoding")
            # "GET /path" without an HTTP version has no headers; newer Pythons then set a plain dict.
            given = {v.strip() for v in (self.headers.get_all("Content-Length", []) if self.headers else [])}
            if not given:
                return b""
            text = given.pop()
            if given or not (text.isascii() and text.isdigit()):
                raise _Refused(400, "bad_length", "Content-Length must be one whole number")
            if len(text) > 15 or int(text) > MAX_BODY:
                raise _Refused(413, "too_large", "body above 8 MB")
            raw, missing = [], int(text)
            deadline = time.monotonic() + REQUEST_TIMEOUT_S
            try:
                while missing:
                    self.connection.settimeout(max(0.001, deadline - time.monotonic()))
                    part = self.rfile.read1(min(missing, 1 << 16))
                    if not part:
                        raise _Refused(400, "incomplete_body", "the connection ended inside the body")
                    raw.append(part)
                    missing -= len(part)
            except TimeoutError:
                raise _Refused(408, "timeout", f"the body did not arrive within {REQUEST_TIMEOUT_S:g} s") from None
            self.connection.settimeout(self.timeout)
            return b"".join(raw)

        def _discard(self) -> None:
            """Read away (at most 16 MB, 2 s) what a refused client is still sending.

            Closing a socket with unread data resets it, and the client may then never see the answer.
            """
            left, deadline = 2 * MAX_BODY, time.monotonic() + 2
            try:
                self.connection.shutdown(socket.SHUT_WR)
                while left > 0 and time.monotonic() < deadline:
                    self.connection.settimeout(max(0.001, deadline - time.monotonic()))
                    part = self.connection.recv(1 << 16)
                    if not part:
                        return
                    left -= len(part)
            except OSError:
                pass

        def _body(self, raw: bytes) -> Any:
            if not raw:
                raise ValueError("a JSON body is required")
            try:
                # Strict UTF-8: json.loads(bytes) would also let through halves of surrogate pairs.
                payload = json.loads(raw.decode("utf-8-sig"))
                if b"\\ud" in raw.lower():  # half of a surrogate pair is not text: it cannot be hashed or stored
                    json.dumps(payload, ensure_ascii=False).encode()
            except RecursionError:
                raise ValueError("JSON nested too deeply") from None
            return payload

        def _route(self, method: str, parts: list[str], query: dict, raw: bytes) -> tuple[str, int, bytes, dict]:
            """Returns ``(route, status, body, extra log fields)``."""
            if parts in (["health"], ["metrics"]):
                route = "/" + parts[0]
                if method != "GET":
                    return route, 405, _err("method_not_allowed", "use GET"), {}
                return route, 200, service.metrics_text().encode() if parts == ["metrics"] else _dump(
                    service.status()), {}
            if parts == ["write"]:
                if method != "POST":
                    return "/write", 405, _err("method_not_allowed", "use POST"), {}
                try:
                    payload = self._body(raw)
                    series = payload["series"]
                    if not isinstance(series, list):
                        raise ValueError("series must be a list")
                    out = service.write(series)
                except (ValueError, KeyError, TypeError, OverflowError) as e:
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
                except (ValueError, OverflowError) as e:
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
                    if not isinstance(doc, dict) or not _DOC_ID.fullmatch(str(doc.get("id", ""))):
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
                if method not in ("GET", "DELETE"):
                    return route, 405, _err("method_not_allowed", "use GET or DELETE"), {}
                routing, refresh = query.get("routing", [None])[0], query.get("refresh", [None])[0]
                if not _DOC_ID.fullmatch(doc_id):
                    return route, 400, _err("bad_request", "invalid id"), {}
                if refresh not in (None, "true", "false", "wait_for"):
                    return route, 400, _err("bad_request", "refresh is true, false or wait_for"), {}
                try:
                    if method == "DELETE":
                        out = service.delete_doc(doc_id, routing, None if refresh == "false" else refresh)
                        status = {"deleted": 200, "not_found": 404, "unavailable": 503}[out["result"]]
                        return route, status, _dump(out), {"doc_id": doc_id, "result": out["result"]}
                    hit = service.get_doc(doc_id, routing)
                except ValueError as e:
                    return route, 400, _err("bad_request", str(e)), {}
                except ShardUnavailableError as e:
                    return route, 503, _err("unavailable", str(e)), {"doc_id": doc_id}
                if hit is None:
                    return route, 404, _err("not_found", doc_id), {"doc_id": doc_id}
                return route, 200, _dump(hit), {"doc_id": doc_id}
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
                    out = service.search(q, k, mode, query.get("preference", [None])[0], operator, allow,
                                         query.get("routing", [None])[0])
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
            request_id = self._request_id()
            try:
                raw = self._read()
            except _Refused as e:
                self.close_connection = True
                self._send(e.status, _err(e.code, str(e)), "unknown", started, request_id, {}, self.path)
                self._discard()
                return
            try:
                url = urlsplit(self.path)
                parts = [unquote(p) for p in url.path.strip("/").split("/") if p]
                query = parse_qs(url.query)
            except ValueError as e:  # for example an unfinished IPv6 address: //[
                self._send(400, _err("bad_target", str(e)), "unknown", started, request_id, {}, self.path)
                return
            try:
                route, status, body, extra = self._route(method, parts, query, raw)
            except Exception as e:  # noqa: BLE001 - a bug must end in an answer and a log line, not in silence
                log_event(LOGGER, "unhandled_error", request_id, error=repr(e), trace=traceback.format_exc())
                route, status, body, extra = "unknown", 500, _err("internal", "unexpected error"), {}
            self._send(status, body, route, started, request_id, extra, self.path)

        def do_GET(self) -> None:  # noqa: N802 - name fixed by http.server
            self._handle("GET")

        def do_POST(self) -> None:  # noqa: N802
            self._handle("POST")

        def do_DELETE(self) -> None:  # noqa: N802
            self._handle("DELETE")

        def do_PUT(self) -> None:  # noqa: N802
            self._handle("PUT")

        def do_HEAD(self) -> None:  # noqa: N802
            self._handle("HEAD")

        def do_PATCH(self) -> None:  # noqa: N802
            self._handle("PATCH")

        def do_OPTIONS(self) -> None:  # noqa: N802
            self._handle("OPTIONS")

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
