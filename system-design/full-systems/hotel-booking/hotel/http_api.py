"""HTTP front end for :class:`~hotel.live.LiveService`.

Routes (JSON in and out, except ``/metrics``):

* ``GET  /search?city=&check_in=&check_out=&rooms=1&source=cache|db``
  hotels with rooms for every night of the stay, cheapest first. ``cache``
  (default) reads the availability cache (seconds behind); ``db`` asks
  every inventory shard (always current, much more expensive).
* ``GET  /hotels/{hotel_id}/availability?check_in=&check_out=``  per room
  type and night, read from the hotel's shard.
* ``POST /reservations``  header ``Idempotency-Key`` (required), body
  ``{guest_id, hotel_id, room_type, check_in, check_out, rooms?, payment:
  {mode: pay_now|pay_at_hotel, card}, channel?}``: hold, pay and confirm.
  201 confirmed; 409 ``sold_out`` (with the night), ``in_progress`` (the
  same key is still running; retry after ``Retry-After``), ``hold_expired``
  or ``reservation_cancelled``; 404 the hotel, room type or night is not on
  sale; 402 declined; 422 the key was used with another body;
  503 payment unavailable (safe to retry with the same key). A retry with
  the same key and body gets the first answer again
  (``Idempotent-Replayed: true``).
* ``POST /holds``  the same body, only the hold (201, or 200 on replay; the
  ``Idempotency-Key`` is optional here, 422 if it was used with another body);
  ``POST /reservations/{id}/confirm`` body ``{payment}`` pays and confirms it.
* ``GET  /reservations/{id}``; ``POST /reservations/{id}/cancel``;
  ``POST /reservations/{id}/modify`` body ``{check_in, check_out}``.
* ``GET  /guests/{guest_id}/reservations?consistency=read_your_writes|replica|primary``
* ``GET  /admin/audit``: oversold nights, counter drift, double charges,
  stale cache entries. ``GET|POST /admin/faults`` body
  ``{payment_timeout_rate?, payment_down?, event_lag_s?}``.
* ``GET  /health``, ``GET /metrics`` (Prometheus text format).

Every response carries ``X-Request-ID`` (the caller's if it is short and
plain, otherwise a new ``req-000001``) and every request writes one JSON
log line with it, also the ones refused before they reach a route: a body
above 64 KiB (413), a bad ``Content-Length`` or a malformed header line that
can hide one (400), a chunked body (411), a body that does not arrive in time
(408), an unknown method (501). Those close the connection, so unread bytes
are never taken for the next request.
A connection that sends nothing for 10 s is closed, so it cannot keep a
thread. There is no cap on the number of connections: that is the job of the
proxy in front, like authentication, which this lesson leaves out.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import itertools
import json
import logging
import re
import socket
import sys
import threading
import time
from dataclasses import dataclass, field
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any
from urllib.parse import parse_qs, urlsplit

from hotel.booking import BadRequest, Result
from hotel.live import LiveConfig, LiveService
from hotel.metrics import log_event
from hotel.model import InvalidStay

#: Port used by ``make run`` and ``make run-all`` (assigned to this lesson).
DEFAULT_PORT = 18144

#: The largest request body read (a booking is a few hundred bytes).
MAX_BODY_BYTES = 64 * 1024

LOGGER = logging.getLogger("hotel.http")

_ID = re.compile(r"[A-Za-z0-9._-]{1,64}")
_RESERVATION = re.compile(r"^/reservations/([A-Za-z0-9._-]{1,80})(?:/(confirm|cancel|modify))?$")
_HOTEL = re.compile(r"^/hotels/([A-Za-z0-9._-]{1,64})/availability$")
_GUEST = re.compile(r"^/guests/([A-Za-z0-9._-]{1,64})/reservations$")
_FIXED = ("/health", "/metrics", "/search", "/reservations", "/holds", "/admin/audit", "/admin/faults")


class Refused(Exception):
    """A request whose body cannot be read: answer ``status`` and close the connection."""

    def __init__(self, status: int, error: str, message: str) -> None:
        super().__init__(message)
        self.status, self.error = status, error


@dataclass
class Reply:
    status: int
    payload: Any
    headers: list[tuple[str, str]] = field(default_factory=list)


def _dump(payload: Any) -> bytes:
    return json.dumps(payload, sort_keys=True, separators=(",", ":"), default=str).encode()


def _q(query: dict, key: str, default: str | None = None) -> str:
    value = query.get(key, [default])[0]
    if value is None:
        raise BadRequest(f"query parameter {key} is required")
    return value


def _from(result: Result) -> Reply:
    headers = list(result.headers)
    if result.replayed:
        headers.append(("Idempotent-Replayed", "true"))
    return Reply(result.status, result.body, headers)


class Api:
    """The routes, independent of the socket handling (so tests can call it directly too)."""

    def __init__(self, live: LiveService) -> None:
        """Serve ``live``; HTTP requests and their latency are counted in its registry."""
        self.live = live
        r = live.registry
        self.m_requests = r.counter("http_requests_total", "HTTP requests by method, route and status.",
                                    ["method", "route", "status"])
        self.m_latency = r.histogram("http_request_duration_seconds", "Server time per HTTP request.")

    def handle(self, method: str, path: str, query: dict, body: dict, headers: dict,
               request_id: str) -> tuple[str, Reply]:
        """Route one request; returns (route, reply)."""
        s = self.live.service
        if path == "/health":
            if method != "GET":
                return path, Reply(405, {"error": "method not allowed"})
            return path, Reply(200, {"status": "ok", "hotels": sum(self.live.inventory.hotels_per_shard()),
                                     "shards": len(self.live.inventory.stores)})
        if path == "/search":
            if method != "GET":
                return path, Reply(405, {"error": "method not allowed"})
            source = _q(query, "source", "cache")
            if source not in ("cache", "db"):
                raise BadRequest("source must be cache or db")
            try:
                rooms = int(_q(query, "rooms", "1"))
            except ValueError:
                raise BadRequest("rooms must be an integer") from None
            if not 1 <= rooms <= 9:
                raise BadRequest("rooms must be from 1 to 9")
            city = _q(query, "city")
            try:
                out = s.search(city, _q(query, "check_in"), _q(query, "check_out"), rooms, source)
            except InvalidStay as err:
                raise BadRequest(str(err)) from None
            return path, Reply(200, {"city": city, **out, "count": len(out["results"]),
                                     "results": out["results"][:50]})
        if path == "/reservations":
            if method != "POST":
                return path, Reply(405, {"error": "method not allowed"})
            key = headers.get("idempotency-key")
            if key is not None and not _ID.fullmatch(key):
                raise BadRequest("Idempotency-Key must be 1 to 64 letters, digits, '.', '_' or '-'")
            return path, _from(s.reserve(body, key, request_id))
        if path == "/holds":
            if method != "POST":
                return path, Reply(405, {"error": "method not allowed"})
            key = headers.get("idempotency-key")
            if key is not None and not _ID.fullmatch(key):
                raise BadRequest("Idempotency-Key must be 1 to 64 letters, digits, '.', '_' or '-'")
            return path, _from(s.create_hold(body, key))
        m = _RESERVATION.match(path)
        if m:
            rid, action = m.group(1), m.group(2)
            route = "/reservations/{id}" + (f"/{action}" if action else "")
            if action is None:
                if method != "GET":
                    return route, Reply(405, {"error": "method not allowed"})
                return route, _from(s.get(rid))
            if method != "POST":
                return route, Reply(405, {"error": "method not allowed"})
            if action == "confirm":
                return route, _from(s.confirm_hold(rid, body.get("payment")))
            if action == "cancel":
                return route, _from(s.cancel(rid))
            ci, co = body.get("check_in"), body.get("check_out")
            if not isinstance(ci, str) or not isinstance(co, str):
                raise BadRequest("check_in and check_out are required")
            return route, _from(s.modify(rid, ci, co))
        m = _HOTEL.match(path)
        if m:
            route = "/hotels/{id}/availability"
            if method != "GET":
                return route, Reply(405, {"error": "method not allowed"})
            hotel_id = m.group(1)
            try:
                store = self.live.inventory.for_hotel(hotel_id)
                rows = store.hotel_availability(hotel_id, _q(query, "check_in"), _q(query, "check_out"))
            except InvalidStay as err:
                raise BadRequest(str(err)) from None
            if not rows:
                known = store.city_of(hotel_id)
                return route, Reply(404, {"error": "not_found", "message": f"no inventory of {hotel_id} for these "
                                          "dates" if known else f"no hotel {hotel_id}"})
            return route, Reply(200, {"hotel_id": hotel_id, "shard": self.live.inventory.shard_index(hotel_id),
                                      "nights": rows})
        m = _GUEST.match(path)
        if m:
            route = "/guests/{id}/reservations"
            if method != "GET":
                return route, Reply(405, {"error": "method not allowed"})
            return route, Reply(200, s.my_bookings(m.group(1), _q(query, "consistency", "read_your_writes")))
        if path == "/admin/audit":
            if method != "GET":
                return path, Reply(405, {"error": "method not allowed"})
            return path, Reply(200, self.live.audit())
        if path == "/admin/faults":
            if method == "GET":
                return path, Reply(200, self.live.faults())
            if method != "POST":
                return path, Reply(405, {"error": "method not allowed"})
            rate = body.get("payment_timeout_rate")
            if rate is not None and (isinstance(rate, bool) or not isinstance(rate, (int, float))
                                     or not 0 <= rate <= 1):
                raise BadRequest("payment_timeout_rate must be a number from 0 to 1")
            down = body.get("payment_down")
            if down is not None and not isinstance(down, bool):
                raise BadRequest("payment_down must be true or false")
            lag = body.get("event_lag_s")
            if lag is not None and (isinstance(lag, bool) or not isinstance(lag, (int, float)) or not 0 <= lag <= 600):
                raise BadRequest("event_lag_s must be a number from 0 to 600")
            return path, Reply(200, self.live.set_faults(rate, down, lag))
        if path in _FIXED:
            return path, Reply(405, {"error": "method not allowed"})
        return "unknown", Reply(404, {"error": "unknown route"})


def _make_handler(api: Api, request_timeout_s: float) -> type[BaseHTTPRequestHandler]:
    ids = itertools.count(1)
    id_lock = threading.Lock()

    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"
        # Headers and body go out in two writes; with Nagle's algorithm on, the body waits for
        # the client's delayed ACK (about 40 ms on Linux) on every keep-alive request.
        disable_nagle_algorithm = True
        timeout = request_timeout_s  # on every read and write of the socket

        def _request_id(self, given: str = "") -> str:
            """The caller's id if it is short and plain, else a new one."""
            if _ID.fullmatch(given):
                return given
            with id_lock:
                return f"req-{next(ids):06d}"

        def _read_body(self) -> bytes:
            """The request body, or :class:`Refused` (then its bytes are still unread)."""
            # http.server gives a request line without a version (HTTP/0.9) a plain empty dict as its headers
            if self.request_version != "HTTP/0.9" and (self.headers.defects or self.headers.get_payload()):
                # A line without a colon, "Content-Length : 5" or a bare carriage return can end the headers early
                # for the parser: the length after it is lost, and the body would be taken for the next request.
                raise Refused(400, "bad_request", "a header line is malformed")
            if self.headers.get("Transfer-Encoding"):
                raise Refused(411, "length_required", "send a Content-Length; chunked bodies are not supported")
            lengths = set(self.headers.get_all("Content-Length", [])) if self.headers else set()
            if not lengths:  # no body; if one was sent all the same, it must not be read as the next request
                self.close_connection = self.close_connection or self.command in ("POST", "PUT")
                return b""
            value = lengths.pop()
            if lengths or not (value.isascii() and value.isdigit()):
                raise Refused(400, "bad_request", "Content-Length must be one whole number")
            left = int(value) if len(value) < 10 else MAX_BODY_BYTES + 1
            if left > MAX_BODY_BYTES:
                raise Refused(413, "body_too_large", f"at most {MAX_BODY_BYTES} bytes")
            deadline = time.monotonic() + self.timeout
            parts = []
            while left:
                try:
                    part = self.rfile.read1(left)
                except TimeoutError:
                    part = b""
                if not part or time.monotonic() > deadline:
                    raise Refused(408, "request_timeout", "the request body did not arrive in time")
                parts.append(part)
                left -= len(part)
            return b"".join(parts)

        def _handle(self, method: str) -> None:
            started = time.perf_counter()
            request_id = self._request_id(self.headers.get("X-Request-ID", ""))
            unread = False
            route = "unknown"
            content_type = "application/json"
            raw = None
            try:
                data = self._read_body()
                try:
                    split = urlsplit(self.path)
                except ValueError:
                    raise BadRequest("the request target is not a valid URL") from None
                path = "/" + split.path.strip("/")
                if path == "/metrics" and method == "GET":
                    route, content_type = "/metrics", "text/plain; version=0.0.4; charset=utf-8"
                    raw = api.live.registry.expose().encode()
                    reply = Reply(200, None)
                else:
                    try:
                        body = json.loads(data or b"{}")
                    except (ValueError, RecursionError):  # also bytes that are not UTF-8, or 60,000 nested lists
                        raise BadRequest("body is not valid JSON") from None
                    if not isinstance(body, dict):
                        raise BadRequest("body must be a JSON object")
                    hdrs = {k.lower(): v for k, v in self.headers.items()}
                    route, reply = api.handle(method, path, parse_qs(split.query), body, hdrs, request_id)
            except BadRequest as err:
                reply = Reply(400, {"error": "bad_request", "message": str(err)})
            except Refused as err:
                unread = self.close_connection = True
                reply = Reply(err.status, {"error": err.error, "message": str(err)})
            except Exception as err:  # noqa: BLE001 - answer and log instead of dropping the connection
                log_event(LOGGER, "handler_error", request_id, error=repr(err))
                reply = Reply(500, {"error": "internal", "message": "unexpected error; see the server log"})
            self._send(method, route, reply, request_id, started, raw, content_type)
            if unread:
                self._linger()

        def _send(self, method: str, route: str, reply: Reply, request_id: str, started: float,
                  raw: bytes | None = None, content_type: str = "application/json") -> None:
            """Count, log and write one answer."""
            body_bytes = raw if raw is not None else _dump(reply.payload)
            duration = time.perf_counter() - started
            # Count before sending: once a client holds its response, the request is already in /metrics.
            api.m_requests.inc(method=method, route=route, status=str(reply.status))
            api.m_latency.observe(duration)
            log_event(LOGGER, "http_request", request_id, method=method, route=route, status=reply.status,
                      duration_ms=round(duration * 1000, 3))
            self.send_response(reply.status)
            self.send_header("Content-Type", content_type)
            self.send_header("Content-Length", str(len(body_bytes)))
            self.send_header("X-Request-ID", request_id)
            for name, value in reply.headers:
                self.send_header(name, value)
            if self.close_connection:
                self.send_header("Connection", "close")
            self.end_headers()
            if method != "HEAD":
                self.wfile.write(body_bytes)

        def _linger(self) -> None:
            """Read away what the client still sends, for a moment: closing on unread bytes resets the
            connection, and the reset can overtake the answer."""
            try:
                self.connection.shutdown(socket.SHUT_WR)
                self.connection.settimeout(min(self.timeout, 1.0))
                deadline = time.monotonic() + 1.0
                while time.monotonic() < deadline and self.connection.recv(65_536):
                    pass
            except OSError:
                pass

        def send_error(self, code: int, message: str | None = None, explain: str | None = None) -> None:
            """What http.server itself refuses (a broken request line, HEAD, PATCH ...): JSON, counted and logged."""
            self.close_connection = True
            if self.request_version == "HTTP/0.9":  # the version was not read yet: still send a status line
                self.request_version = "HTTP/1.1"
            method = self.command if self.command in ("HEAD", "OPTIONS", "PATCH") else "other"
            phrase = self.responses.get(code, ("refused",))[0]
            reply = Reply(code, {"error": phrase.lower().replace(" ", "_"), "message": message or phrase})
            # only an unknown method (501) comes after this request's headers were read
            given = self.headers.get("X-Request-ID", "") if code == 501 else ""
            self._send(method, "unknown", reply, self._request_id(given), time.perf_counter())
            self._linger()

        def do_GET(self) -> None:  # noqa: N802 - name fixed by http.server
            self._handle("GET")

        def do_POST(self) -> None:  # noqa: N802
            self._handle("POST")

        def do_PUT(self) -> None:  # noqa: N802
            self._handle("PUT")

        def do_DELETE(self) -> None:  # noqa: N802
            self._handle("DELETE")

        def log_message(self, format: str, *args: Any) -> None:  # noqa: A002
            """Silence the default access log: the structured line above replaces it."""

    return Handler


class _Server(ThreadingHTTPServer):
    daemon_threads = True
    request_queue_size = 128

    def handle_error(self, request: Any, client_address: Any) -> None:
        """Log a handler crash as one JSON line instead of a traceback."""
        log_event(LOGGER, "handler_crashed", None, error=repr(sys.exc_info()[1]))


def make_server(live: LiveService, host: str = "127.0.0.1", port: int = 0,
                request_timeout_s: float = 10.0) -> ThreadingHTTPServer:
    """Create (not start) a server around ``live``; ``port=0`` picks a free port."""
    api = Api(live)
    server = _Server((host, port), _make_handler(api, request_timeout_s))
    server.api = api
    return server


def serve_in_background(server: ThreadingHTTPServer, poll_interval: float = 0.05) -> threading.Thread:
    """Run ``serve_forever`` on a daemon thread; a short poll keeps shutdown fast."""
    thread = threading.Thread(target=server.serve_forever, kwargs={"poll_interval": poll_interval}, daemon=True)
    thread.start()
    return thread


def main() -> None:  # pragma: no cover - manual demo
    logging.basicConfig(level=logging.INFO, format="%(message)s")
    live = LiveService(LiveConfig()).start()
    srv = make_server(live, port=DEFAULT_PORT)
    print(f"serving on http://127.0.0.1:{DEFAULT_PORT}: GET /search, POST /reservations, POST /holds, "
          "/reservations/{id}[/confirm|cancel|modify], GET /guests/{id}/reservations, /admin/audit, "
          "/admin/faults, /health, /metrics  (Ctrl-C to stop)", flush=True)
    try:
        srv.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        live.stop()


if __name__ == "__main__":  # pragma: no cover
    main()
