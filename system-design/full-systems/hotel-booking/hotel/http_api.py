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
  same key is still running; retry after ``Retry-After``) or
  ``hold_expired``; 402 declined; 422 the key was used with another body;
  503 payment unavailable (safe to retry with the same key). A retry with
  the same key and body gets the first answer again
  (``Idempotent-Replayed: true``).
* ``POST /holds``  the same body, only the hold (201, or 200 on replay);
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
log line with it.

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

LOGGER = logging.getLogger("hotel.http")

_ID = re.compile(r"^[A-Za-z0-9._-]{1,64}$")
_RESERVATION = re.compile(r"^/reservations/([A-Za-z0-9._-]{1,80})(?:/(confirm|cancel|modify))?$")
_HOTEL = re.compile(r"^/hotels/([A-Za-z0-9._-]{1,64})/availability$")
_GUEST = re.compile(r"^/guests/([A-Za-z0-9._-]{1,64})/reservations$")
_FIXED = ("/health", "/metrics", "/search", "/reservations", "/holds", "/admin/audit", "/admin/faults")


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
            if key is not None and not _ID.match(key):
                raise BadRequest("Idempotency-Key must be 1 to 64 letters, digits, '.', '_' or '-'")
            return path, _from(s.reserve(body, key, request_id))
        if path == "/holds":
            if method != "POST":
                return path, Reply(405, {"error": "method not allowed"})
            key = headers.get("idempotency-key")
            if key is not None and not _ID.match(key):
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
                return route, Reply(404, {"error": "not_found", "message": f"no hotel {hotel_id}"})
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


def _make_handler(api: Api) -> type[BaseHTTPRequestHandler]:
    ids = itertools.count(1)
    id_lock = threading.Lock()

    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"
        # Headers and body go out in two writes; with Nagle's algorithm on, the body waits for
        # the client's delayed ACK (about 40 ms on Linux) on every keep-alive request.
        disable_nagle_algorithm = True

        def _handle(self, method: str) -> None:
            started = time.perf_counter()
            given = self.headers.get("X-Request-ID", "")
            if _ID.match(given):
                request_id = given
            else:
                with id_lock:
                    request_id = f"req-{next(ids):06d}"
            split = urlsplit(self.path)
            path = "/" + split.path.strip("/")
            route = "unknown"
            content_type = "application/json"
            raw = None
            try:
                length = int(self.headers.get("Content-Length", "0") or 0)
                data = self.rfile.read(length) if length else b""
                if path == "/metrics" and method == "GET":
                    route, content_type = "/metrics", "text/plain; version=0.0.4; charset=utf-8"
                    raw = api.live.registry.expose().encode()
                    reply = Reply(200, None)
                else:
                    try:
                        body = json.loads(data or b"{}")
                    except (ValueError, UnicodeDecodeError):
                        raise BadRequest("body is not valid JSON") from None
                    if not isinstance(body, dict):
                        raise BadRequest("body must be a JSON object")
                    hdrs = {k.lower(): v for k, v in self.headers.items()}
                    route, reply = api.handle(method, path, parse_qs(split.query), body, hdrs, request_id)
            except BadRequest as err:
                reply = Reply(400, {"error": "bad_request", "message": str(err)})
            except Exception as err:  # noqa: BLE001 - answer and log instead of dropping the connection
                log_event(LOGGER, "handler_error", request_id, error=repr(err))
                reply = Reply(500, {"error": "internal", "message": "unexpected error; see the server log"})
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
            self.end_headers()
            self.wfile.write(body_bytes)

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


def make_server(live: LiveService, host: str = "127.0.0.1", port: int = 0) -> ThreadingHTTPServer:
    """Create (not start) a server around ``live``; ``port=0`` picks a free port."""
    api = Api(live)
    server = _Server((host, port), _make_handler(api))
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
