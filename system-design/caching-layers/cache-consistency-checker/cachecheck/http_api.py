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

A request that cannot be read (a broken target or header
line, a bad length, a chunked body)
gets one error answer, and the connection is closed, so that nothing in it is
taken for the next request.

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
from collections.abc import Callable
from dataclasses import asdict, fields
from email.errors import FirstHeaderLineIsContinuationDefect, MissingHeaderBodySeparatorDefect
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any
from urllib.parse import parse_qs, urlencode, urlsplit

from cachecheck.clock import SystemClock
from cachecheck.metrics import expose, log_event
from cachecheck.model import Answer, Event, Row, StreamGap, Unreachable, digest_of
from cachecheck.service import Service, demo_fleet

#: Port used by ``make run`` and ``make run-all`` (assigned to this lesson).
DEFAULT_PORT = 18153

LOGGER = logging.getLogger("cachecheck.http")

_NAME = re.compile(r"^[A-Za-z0-9._:-]{1,128}$")
_REQUEST_ID = re.compile(r"^[A-Za-z0-9._-]{1,64}$")
_MAX_BODY = 64 * 1024
_MAX_DRAIN = 1024 * 1024  # a refused body up to this size is read away, so that its sender gets the answer
#: Header lines at which Python's parser stops or which it skips: what they, or the lines after them, say is lost.
#: (Its other "defects" are mostly about multipart bodies, which it does not see here.)
_BROKEN_HEADERS = (MissingHeaderBodySeparatorDefect, FirstHeaderLineIsContinuationDefect)
_METHODS = {"GET", "PUT", "POST", "DELETE"}

#: A connection that sends nothing for this long is closed; otherwise half a request holds a thread for ever.
REQUEST_TIMEOUT_S = 10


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
                digest_of(value)  # a value that has no UTF-8 form is a ValueError too
            except (ValueError, KeyError, TypeError, RecursionError):  # the last one: nested too deeply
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
        timeout = REQUEST_TIMEOUT_S

        def _body(self) -> bytes:
            """The whole request body. Whatever cannot be read to its end also ends the connection."""
            keep, self.close_connection = self.close_connection, True
            # "Content-Length : 5", a line without a colon or a bare carriage return can end the headers early for the
            # parser (what is left becomes the payload): there may be a body that we do not know of.
            if getattr(self.headers, "get_payload", str)() or any(
                    isinstance(defect, _BROKEN_HEADERS) for defect in getattr(self.headers, "defects", ())):
                raise _Refused(400, "invalid_headers")
            if "Transfer-Encoding" in self.headers:
                raise _Refused(411, "length_required", message="send a Content-Length, not chunks")
            # An HTTP/0.9 request has no headers at all; http.server then sets a plain dict.
            lengths = self.headers.get_all("Content-Length", ["0"]) if self.headers else ["0"]
            digits = lengths[0].strip()
            if len(lengths) > 1 or not re.fullmatch("[0-9]+", digits):
                raise _Refused(400, "invalid_length")
            digits = digits.lstrip("0") or "0"
            if len(digits) > 9 or int(digits) > _MAX_BODY:  # int() itself refuses thousands of digits
                left = int(digits) if len(digits) <= 9 else _MAX_DRAIN + 1
                while 0 < left <= _MAX_DRAIN and (chunk := self.rfile.read(min(left, 65_536))):
                    left -= len(chunk)
                raise _Refused(413, "body_too_large")
            body = self.rfile.read(int(digits))
            if len(body) < int(digits):
                raise _Refused(400, "incomplete_body")
            self.close_connection = keep
            return body

        def _handle(self) -> None:
            started = time.perf_counter()
            route = "refused"  # a label of its own, so that a scan of bad paths adds one series
            request_id = self._request_id()
            try:
                body = self._body()
                try:
                    url = urlsplit(self.path)
                except ValueError:
                    raise _Refused(400, "invalid_target") from None
                parts = [part for part in url.path.split("/") if part]
                if not all(_NAME.match(part) for part in parts):
                    raise _Refused(400, "invalid_name", message="1 to 128 of letters, digits and . _ : -")
                route, status, payload = _answer(service, self.command, parts, parse_qs(url.query), body)
            except _Refused as refused:
                status, payload = refused.status, refused.body
            except Unreachable as down:
                status, payload = 503, {"error": "unreachable", "message": str(down)}
            except OSError:
                raise  # the client is gone or too slow: http.server closes the connection
            except Exception as error:
                log_event(LOGGER, "request_failed", level=logging.ERROR, request_id=request_id, error=repr(error))
                status, payload = 500, {"error": "internal"}
            self._send(status, payload, route, request_id, started)

        def _request_id(self) -> str:
            headers = getattr(self, "headers", None)  # not there yet when the request line is broken
            given = headers.get("X-Request-ID", "") if headers else ""
            return given if _REQUEST_ID.match(given) else f"req-{next(ids):06d}"

        def send_error(self, code: int, message: str | None = None, explain: str | None = None) -> None:
            """What http.server refuses by itself, in the shape of every other answer."""
            self.close_connection = True  # whatever follows was not read
            self.request_version = ""  # not "HTTP/0.9", which a broken version leaves on 3.12: it gets no headers
            error = "unsupported_method" if code == 501 else "bad_request"
            self._send(int(code), {"error": error}, "refused", self._request_id(), time.perf_counter())

        def _send(self, status: int, payload: Any, route: str, request_id: str, started: float) -> None:
            text = isinstance(payload, str)
            data = payload.encode() if text else json.dumps(payload, sort_keys=True, separators=(",", ":")).encode()
            seconds = time.perf_counter() - started
            # Count before sending: a client that has its response finds the request on /metrics.
            method = self.command if self.command in _METHODS else "other"  # clients can make up methods
            service.count_request(method, route, status, seconds)
            log_event(LOGGER, "http_request", request_id=request_id, method=method, route=route, status=status,
                      duration_ms=round(seconds * 1000, 3))
            self.send_response(status)
            self.send_header("Content-Type", "text/plain; version=0.0.4; charset=utf-8" if text
                             else "application/json")
            self.send_header("Content-Length", str(len(data)))
            self.send_header("X-Request-ID", request_id)
            if self.close_connection:
                self.send_header("Connection", "close")
            self.end_headers()
            if self.command != "HEAD":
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


def _record(kind: type, body: Any) -> Any:
    """Build a dataclass from an answer. Fields that a newer server added are ignored."""
    return kind(**{field.name: body[field.name] for field in fields(kind)})


def _is_event(event: Event) -> bool:
    return (isinstance(event.key, (str, type(None)))
            and all(isinstance(n, (int, float)) for n in (event.offset, event.version, event.commit_ms)))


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

    def _ask(self, decode: Callable[[Any], Any], path: str, **query: int) -> Any:
        """Call ``path`` and decode the answer. One that has another shape is no answer."""
        status, body = self._call(path, **query)
        try:
            if status == 410 and body["first_offset"] > query["from"]:
                raise StreamGap(body["first_offset"])
            decoded = decode(body) if status == 200 else None
        except (KeyError, TypeError, AttributeError) as error:
            raise Unreachable(f"{path}: {error!r}") from None
        if decoded is None:
            raise Unreachable(f"{path}: an answer without a meaning")
        return decoded

    def replicas(self) -> list[str]:
        """``GET /replicas``."""
        return self._ask(lambda body: names if isinstance(names := body["replicas"], list) else None, "/replicas")

    def get(self, replica: str, key: str, offset: int) -> Answer:
        """``GET /replicas/<name>/items/<key>``."""
        def decode(body: Any) -> Answer | None:
            answer = _record(Answer, body)
            clear = answer.state in ("miss", "not_found") or answer.state == "hit" and isinstance(answer.version, int)
            return answer if clear else None

        return self._ask(decode, f"/replicas/{replica}/items/{key}", offset=offset)

    def read_stream(self, offset: int, limit: int) -> list[Event]:
        """``GET /stream``; status 410 becomes :class:`~cachecheck.model.StreamGap`."""
        def decode(body: Any) -> list[Event] | None:
            events = [_record(Event, event) for event in body["events"]]
            return events if all(map(_is_event, events)) else None

        return self._ask(decode, "/stream", **{"from": offset, "limit": limit})

    def read_database(self, key: str) -> Row:
        """``GET /database/<key>``."""
        def decode(body: Any) -> Row | None:
            row = _record(Row, body)
            return row if isinstance(row.version, int) and isinstance(row.value, (str, type(None))) else None

        return self._ask(decode, f"/database/{key}")

    def trace(self, key: str) -> list[dict[str, Any]]:
        """``GET /trace/<key>``."""
        return self._ask(lambda body: found if isinstance(found := body["records"], list) else None, f"/trace/{key}")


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
