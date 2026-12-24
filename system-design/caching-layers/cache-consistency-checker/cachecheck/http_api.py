"""The HTTP side: one server for the fleet and the checker, and the client the checker uses.

The system under test:

* ``GET|PUT|DELETE /items/<key>``: the application. ``GET`` takes ``?replica=r1``; ``PUT`` takes ``{"value": "..."}``
* ``GET /replicas``, ``POST /replicas/<name>``: list the serving replicas, add one
* ``GET /replicas/<name>/items/<key>?offset=<n>``: one plain cache read, a miss stays a miss
* ``GET /stream?from=<offset>&limit=<n>``: change events; 410 when the offset was trimmed
* ``GET /database/<key>``: the row itself, ``GET /trace/<key>``: its trace records
* ``PUT|DELETE /faults/<name>``: break something on purpose, and repair it

The checker:

* ``GET /report``, ``GET /findings``, ``GET /metrics``, ``GET /health``

:class:`HttpSystem` implements :class:`~cachecheck.model.SystemClient` with
these calls. Anything but a clear answer becomes
:class:`~cachecheck.model.Unreachable`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import http.client
import itertools
import json
import logging
import re
import threading
import time
from dataclasses import asdict
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any
from urllib.parse import parse_qs, urlencode, urlsplit

from cachecheck.clock import SystemClock
from cachecheck.metrics import expose, log_event
from cachecheck.model import Answer, Event, Row, StreamGap, Unreachable
from cachecheck.service import Service, demo_fleet

#: Port used by ``make run`` and ``make run-all`` (assigned to this lesson).
DEFAULT_PORT = 18153

LOGGER = logging.getLogger("cachecheck.http")

_NAME = re.compile(r"^[A-Za-z0-9._:-]{1,128}$")
_REQUEST_ID = re.compile(r"^[A-Za-z0-9._-]{1,64}$")
_MAX_BODY = 64 * 1024


class _Refused(Exception):
    """A request the API answers with an error status."""

    def __init__(self, status: int, error: str, **details: Any) -> None:
        super().__init__(error)
        self.status = status
        self.body = {"error": error, **details}


def _number(query: dict[str, list[str]], name: str, default: int) -> int:
    text = query.get(name, [str(default)])[0]
    if not re.fullmatch(r"\d{1,12}", text):
        raise _Refused(400, f"invalid_{name}")
    return int(text)


def _answer(service: Service, method: str, parts: list[str], query: dict[str, list[str]],
            body: bytes) -> tuple[str, int, Any]:
    """Serve one request: ``(route template, status, JSON body or text)``. May raise :class:`_Refused`."""
    fleet, checker = service.fleet, service.checker
    match method, parts:
        case "GET", ["health"]:
            return "/health", 200, {"status": "ok"}
        case "GET", ["metrics"]:
            return "/metrics", 200, expose(service.families())
        case "GET", ["report"]:
            return "/report", 200, checker.report()
        case "GET", ["findings"]:
            return "/findings", 200, {"findings": checker.findings_view()}
        case "GET", ["items", key]:
            replica = query.get("replica", [fleet.replicas()[0]])[0]
            row = fleet.read(key, replica)
            return "/items/{key}", 200 if row.value is not None else 404, {"key": key, **asdict(row)}
        case "PUT", ["items", key]:
            try:
                value = json.loads(body)["value"]
            except (ValueError, KeyError, TypeError):
                value = None
            if not isinstance(value, str):
                raise _Refused(400, "invalid_body", message='send {"value": "text"}')
            return "/items/{key}", 200, asdict(fleet.write(key, value))
        case "DELETE", ["items", key]:
            return "/items/{key}", 200, asdict(fleet.write(key, None))
        case "GET", ["replicas"]:
            return "/replicas", 200, {"replicas": fleet.replicas()}
        case "POST", ["replicas", name]:
            try:
                fleet.add_replica(name)
            except ValueError as error:
                raise _Refused(409, "exists", message=str(error)) from None
            return "/replicas/{name}", 201, {"replicas": fleet.replicas()}
        case "GET", ["replicas", name, "items", key]:
            answer = fleet.get(name, key, _number(query, "offset", 0))
            return "/replicas/{name}/items/{key}", 200, asdict(answer)
        case "GET", ["stream"]:
            try:
                events = fleet.read_stream(_number(query, "from", 0), min(_number(query, "limit", 500), 500))
            except StreamGap as gap:
                raise _Refused(410, "trimmed", first_offset=gap.first_offset) from None
            return "/stream", 200, {"events": [asdict(event) for event in events]}
        case "GET", ["database", key]:
            return "/database/{key}", 200, asdict(fleet.read_database(key))
        case "GET", ["trace", key]:
            return "/trace/{key}", 200, {"records": fleet.trace(key)}
        case ("PUT" | "DELETE"), ["faults", name]:
            if not service.set_fault(name, method == "PUT"):
                raise _Refused(404, "unknown_fault")
            return "/faults/{name}", 200, {"fault": name, "on": method == "PUT"}
    raise _Refused(404, "unknown_route")


def _make_handler(service: Service) -> type[BaseHTTPRequestHandler]:
    """Build a handler class bound to ``service`` (http.server wants a class)."""
    ids = itertools.count(1)

    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"
        # Headers and body are two writes; without this the body waits for a delayed ACK (about 40 ms).
        disable_nagle_algorithm = True

        def _handle(self) -> None:
            started = time.perf_counter()
            given = self.headers.get("X-Request-ID", "")
            request_id = given if _REQUEST_ID.match(given) else f"req-{next(ids):06d}"
            url = urlsplit(self.path)
            parts = [part for part in url.path.split("/") if part]
            length = self.headers.get("Content-Length", "0")
            route = "refused"  # a label of its own, so that a scan of bad paths adds one series
            try:
                if not length.isdecimal() or int(length) > _MAX_BODY:
                    self.close_connection = True  # the body is not read, so the connection cannot be reused
                    raise _Refused(413, "body_too_large")
                body = self.rfile.read(int(length))
                if not all(_NAME.match(part) for part in parts):
                    raise _Refused(400, "invalid_name", message="1 to 128 of letters, digits and . _ : -")
                route, status, payload = _answer(service, self.command, parts, parse_qs(url.query), body)
            except _Refused as refused:
                status, payload = refused.status, refused.body
            except Unreachable as down:
                status, payload = 503, {"error": "unreachable", "message": str(down)}
            text = isinstance(payload, str)
            data = payload.encode() if text else json.dumps(payload, sort_keys=True, separators=(",", ":")).encode()
            seconds = time.perf_counter() - started
            # Count before sending: a client that has its response finds the request on /metrics.
            service.count_request(self.command, route, status, seconds)
            log_event(LOGGER, "http_request", request_id=request_id, method=self.command, route=route, status=status,
                      duration_ms=round(seconds * 1000, 3))
            self.send_response(status)
            self.send_header("Content-Type", "text/plain; version=0.0.4; charset=utf-8" if text
                             else "application/json")
            self.send_header("Content-Length", str(len(data)))
            self.send_header("X-Request-ID", request_id)
            self.end_headers()
            self.wfile.write(data)

        do_GET = do_PUT = do_POST = do_DELETE = _handle

        def log_message(self, format: str, *args: Any) -> None:  # noqa: A002 - name fixed by http.server
            """Silence the default access log: the JSON line above replaces it."""

    return Handler


def make_server(service: Service, port: int = 0) -> ThreadingHTTPServer:
    """Create (not start) a server on 127.0.0.1; ``port=0`` picks a free port."""
    server = ThreadingHTTPServer(("127.0.0.1", port), _make_handler(service))
    server.daemon_threads = True
    return server


def serve_in_background(server: ThreadingHTTPServer) -> threading.Thread:
    """Run ``serve_forever`` on a daemon thread; the short poll keeps shutdown fast."""
    thread = threading.Thread(target=server.serve_forever, kwargs={"poll_interval": 0.02}, daemon=True)
    thread.start()
    return thread


class HttpSystem:
    """:class:`~cachecheck.model.SystemClient` over HTTP, on one kept connection.

    Used by one checker, whose ticks never overlap, so the connection needs no lock.
    """

    def __init__(self, port: int, timeout_s: float = 0.5) -> None:
        """``timeout_s`` bounds how long one silent server can hold up a tick."""
        self._connection = http.client.HTTPConnection("127.0.0.1", port, timeout=timeout_s)

    def _call(self, path: str, **query: int) -> tuple[int, Any]:
        reused = self._connection.sock is not None
        try:
            self._connection.request("GET", path + ("?" + urlencode(query) if query else ""))
            response = self._connection.getresponse()
            status, body = response.status, json.loads(response.read())
        except (OSError, http.client.HTTPException, ValueError) as error:
            self._connection.close()
            if reused and not isinstance(error, TimeoutError):
                return self._call(path, **query)  # the server closed an idle connection: try once on a new one
            raise Unreachable(f"{path}: {error}") from None
        if status not in (200, 410):
            raise Unreachable(f"{path}: status {status}")
        return status, body

    def replicas(self) -> list[str]:
        """``GET /replicas``."""
        return self._call("/replicas")[1]["replicas"]

    def get(self, replica: str, key: str, offset: int) -> Answer:
        """``GET /replicas/<name>/items/<key>``."""
        return Answer(**self._call(f"/replicas/{replica}/items/{key}", offset=offset)[1])

    def read_stream(self, offset: int, limit: int) -> list[Event]:
        """``GET /stream``; status 410 becomes :class:`~cachecheck.model.StreamGap`."""
        status, body = self._call("/stream", **{"from": offset, "limit": limit})
        if status == 410:
            raise StreamGap(body["first_offset"])
        return [Event(**event) for event in body["events"]]

    def read_database(self, key: str) -> Row:
        """``GET /database/<key>``."""
        return Row(**self._call(f"/database/{key}")[1])

    def trace(self, key: str) -> list[dict[str, Any]]:
        """``GET /trace/<key>``."""
        return self._call(f"/trace/{key}")[1]["records"]


def start_demo(port: int = 0) -> tuple[Service, ThreadingHTTPServer]:
    """Start what ``make run`` serves: the server, and a checker that calls it over HTTP."""
    clock = SystemClock()
    service = Service(demo_fleet(clock), clock)
    server = make_server(service, port)
    service.watch(HttpSystem(server.server_address[1]))  # the port is only known once the socket exists
    serve_in_background(server)
    service.start()
    return service, server


def main() -> None:
    """Serve on the lesson's port until Ctrl-C."""
    logging.basicConfig(level=logging.INFO, format="%(message)s")
    service, server = start_demo(DEFAULT_PORT)
    print(f"serving on http://127.0.0.1:{server.server_address[1]}: /items/<key>, /report, /findings, /faults/<name>, "
          "/metrics  (Ctrl-C to stop)", flush=True)
    service.wait()


if __name__ == "__main__":
    main()
