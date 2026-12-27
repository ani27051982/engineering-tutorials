"""HTTP front end for :class:`~amqp_broker.broker.Broker` (a small management-style API).

Routes (JSON in and out, except ``/metrics``):

* ``PUT /exchanges/<name>``  body ``{"type", "durable"?, "alternate_exchange"?, "hash_header"?}``
* ``PUT /queues/<name>``     body ``{"durable"?, "arguments"?}``  (``x-message-ttl``, ``x-max-length``, ...)
* ``GET /queues/<name>``     ready, unacked, consumers
* ``DELETE /queues/<name>``
* ``POST /bindings``         body ``{"exchange", "queue", "routing_key"?, "arguments"?}``
  (``DELETE /bindings`` with the same body unbinds)
* ``POST /exchanges/<name>/publish`` body ``{"routing_key", "body", "properties"?, "mandatory"?}``;
  ``<name>`` ``amq.default`` is the default exchange. Publishes on a
  channel in confirm mode; the answer says where the message went, whether
  it was returned and the confirm (``ack``, ``nack`` or ``pending``).
* ``POST /queues/<name>/get`` body ``{"count"?, "ack_mode"?}``: pull up to
  ``count`` messages (``manual`` keeps them unacked on the caller's channel)
* ``POST /ack``, ``POST /nack``, ``POST /reject`` body ``{"delivery_tag", "multiple"?, "requeue"?}``
* ``GET /overview``, ``GET /health``, ``GET /metrics`` (Prometheus text format)

Delivery tags belong to a channel, as in AMQP. The ``X-Channel`` header
names the caller's channel (default ``http``): each client should use its
own, so that ``multiple`` acks only its own deliveries. HTTP has no
connection whose end would show that a client died, so a channel that made no
request for ``CHANNEL_IDLE_MS`` (5 minutes) is closed and its unacked messages
go back to their queues.

Only the pull side of the broker is here (``basic.get``): push consumers,
prefetch and single active consumer need the Python API.

Errors: 404 unknown exchange, queue or route; 405 wrong method; 400 bad
request or argument, or an unknown delivery tag; 409 a redeclaration with
other settings; 503 with ``Retry-After: 1`` while the memory alarm blocks
publishers or while ``MAX_CHANNELS`` channels are open. A body is read before
anything is answered: 413 above ``MAX_BODY_BYTES``, 411 for a chunked one, 408
when it does not arrive in time, 400 for a broken header line, which may hide
its length. These close the connection, because what is left of the body would
otherwise be read as the next request.

Every response carries ``X-Request-ID`` (the caller's if it is short and
plain, otherwise a new ``req-000001``) and every request writes one JSON log
line with it.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import itertools
import json
import logging
import math
import re
import socket
import sys
import threading
import time
from collections import deque
from dataclasses import dataclass, field
from email.errors import FirstHeaderLineIsContinuationDefect, MissingHeaderBodySeparatorDefect
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any
from urllib.parse import unquote, urlsplit

from amqp_broker.broker import Broker, Channel
from amqp_broker.clock import SystemClock
from amqp_broker.metrics import log_event
from amqp_broker.model import (
    BrokerDown,
    ChannelClosed,
    Conflict,
    ConnectionBlocked,
    NotFound,
    PreconditionFailed,
    Properties,
    UnknownDeliveryTag,
)

#: Port used by ``make run`` and ``make run-all`` (assigned to this lesson).
DEFAULT_PORT = 18127

#: Largest request body, in bytes.
MAX_BODY_BYTES = 1024 * 1024
#: Deepest nesting of a JSON body (message headers are the only place that nests at all).
MAX_JSON_DEPTH = 32
#: A channel without a request for this long is closed (it must outlast the slowest job of a worker).
CHANNEL_IDLE_MS = 300_000
#: Most channels open at the same time: the client chooses the names.
MAX_CHANNELS = 2_000

LOGGER = logging.getLogger("amqp_broker.http")

_REQUEST_ID = re.compile(r"^[A-Za-z0-9._-]{1,64}$")
_CHANNEL = re.compile(r"^[A-Za-z0-9._-]{1,64}$")
_DIGITS = re.compile(r"[0-9]+")

#: Header lines at which Python's parser stops or which it skips: what they, or the lines after them, say is lost.
#: (Its other "defects" are mostly about multipart bodies, which it does not see here.)
_BROKEN_HEADERS = (MissingHeaderBodySeparatorDefect, FirstHeaderLineIsContinuationDefect)

#: Methods of the paths without a name in them.
_FIXED = {"health": ("GET",), "overview": ("GET",), "metrics": ("GET",), "bindings": ("POST", "DELETE"),
          "ack": ("POST",), "nack": ("POST",), "reject": ("POST",)}


def match_route(parts: list[str]) -> tuple[str, tuple[str, ...]]:
    """(route template, allowed methods) of a path, or ``("unknown", ())``.

    The template is the ``route`` label on ``/metrics``, so it comes from a
    fixed set and never from what the client wrote.
    """
    if len(parts) == 1 and parts[0] in _FIXED:
        return "/" + parts[0], _FIXED[parts[0]]
    if len(parts) == 2 and parts[0] == "exchanges":
        return "/exchanges/{name}", ("PUT",)
    if len(parts) == 3 and parts[0] == "exchanges" and parts[2] == "publish":
        return "/exchanges/{name}/publish", ("POST",)
    if len(parts) == 2 and parts[0] == "queues":
        return "/queues/{name}", ("GET", "PUT", "DELETE")
    if len(parts) == 3 and parts[0] == "queues" and parts[2] == "get":
        return "/queues/{name}/get", ("POST",)
    return "unknown", ()


@dataclass
class Reply:
    status: int
    payload: Any
    headers: list[tuple[str, str]] = field(default_factory=list)


def _dump(payload: Any) -> bytes:
    return json.dumps(payload, sort_keys=True, separators=(",", ":"), default=str).encode()


def _flag(body: dict[str, Any], name: str, default: bool) -> bool:
    """A JSON boolean. ``"false"`` is a non-empty string, so ``bool()`` would take it for true."""
    value = body.get(name, default)
    if not isinstance(value, bool):
        raise PreconditionFailed(f"{name} must be true or false")
    return value


def _arguments(body: dict[str, Any]) -> dict[str, Any]:
    args = body.get("arguments")
    if args is not None and not isinstance(args, dict):
        raise PreconditionFailed("arguments must be an object")
    return args or {}


def _parse_json(data: bytes) -> dict[str, Any]:
    """The JSON object in ``data``; refuses what the broker could not write out again as JSON."""
    try:
        body = json.loads(data or b"{}")
    except (ValueError, RecursionError):
        raise PreconditionFailed("body is not valid JSON") from None
    if not isinstance(body, dict):
        raise PreconditionFailed("body must be a JSON object")
    todo: list[tuple[Any, int]] = [(body, 1)]
    while todo:
        value, depth = todo.pop()
        if depth > MAX_JSON_DEPTH:
            raise PreconditionFailed(f"body is nested deeper than {MAX_JSON_DEPTH} levels")
        if isinstance(value, dict):
            todo.extend((v, depth + 1) for kv in value.items() for v in kv)
        elif isinstance(value, list):
            todo.extend((v, depth + 1) for v in value)
        elif isinstance(value, float) and not math.isfinite(value):
            raise PreconditionFailed("NaN and Infinity are not JSON numbers")
        elif isinstance(value, str):
            try:
                value.encode()
            except UnicodeEncodeError:
                raise PreconditionFailed("body holds half of a surrogate pair, which is not text") from None
    return body


class _Refused(Exception):
    """A request whose body was not read to its end: answer, then close the connection."""

    def __init__(self, status: int, error: str, message: str) -> None:
        super().__init__(message)
        self.status = status
        self.error = error


class Api:
    """The routes, independent of the socket handling (so tests can call it directly too)."""

    def __init__(self, broker: Broker) -> None:
        """Serve ``broker``; HTTP requests and their latency are counted in its registry."""
        self.broker = broker
        self.channels: dict[str, Channel] = {}
        self._last_used: dict[str, float] = {}
        self._next_tag = 1  # above every tag of a closed channel
        self._lock = threading.Lock()
        r = broker.registry
        self.m_requests = r.counter("http_requests_total", "HTTP requests by method, route template and status.",
                                    ["method", "route", "status"])
        self.m_latency = r.histogram("http_request_duration_seconds", "Server time per HTTP request.")

    def channel(self, name: str) -> Channel:
        """The broker channel behind an ``X-Channel`` name (opened on first use, in confirm mode)."""
        with self._lock:
            ch = self.channels.get(name)
            if ch is None or not ch.open:
                if ch is None and len(self.channels) >= MAX_CHANNELS:
                    raise ConnectionBlocked(f"{MAX_CHANNELS} channels are open; idle ones close by themselves")
                if ch is not None:
                    self._next_tag = max(self._next_tag, ch.next_tag)
                ch = self.broker.channel()
                ch.confirm_select()
                # Tags go on where closed channels stopped: a late ack for an old delivery must not
                # hit a new one that happens to have the same tag.
                ch.next_tag = self._next_tag
                # The answer to a publish tells about its confirm and its return, so nobody reads these.
                ch.confirms, ch.returns = deque(maxlen=0), deque(maxlen=0)
                self.channels[name] = ch
            self._last_used[name] = self.broker.clock.now_ms()
            return ch

    def close_idle_channels(self, idle_ms: float = CHANNEL_IDLE_MS) -> int:
        """Close channels without a request for ``idle_ms``; their unacked messages go back. Returns how many."""
        with self._lock:
            limit = self.broker.clock.now_ms() - idle_ms
            idle = [name for name, used in self._last_used.items() if used <= limit]
            for name in idle:
                ch = self.channels.pop(name)
                del self._last_used[name]
                self._next_tag = max(self._next_tag, ch.next_tag)
                ch.close()
        for name in idle:
            log_event(LOGGER, "channel_idle_closed", None, channel=name)
        return len(idle)

    def handle(self, method: str, parts: list[str], body: dict[str, Any], channel: str) -> tuple[str, Reply]:
        """Route one request; returns (route template, reply)."""
        b = self.broker
        route, allowed = match_route(parts)
        if not allowed:
            return route, Reply(404, {"error": "unknown route"})
        if method not in allowed:
            return route, Reply(405, {"error": "method not allowed"}, [("Allow", ", ".join(allowed))])
        if method == "GET" and parts == ["health"]:
            return "/health", Reply(200, {"status": "ok" if b.alive else "down"})
        if method == "GET" and parts == ["overview"]:
            return "/overview", Reply(200, b.overview())
        if parts[:1] == ["exchanges"] and len(parts) == 2 and method == "PUT":
            kind = body.get("type")
            if not isinstance(kind, str):
                raise PreconditionFailed("type is required")
            ex = b.declare_exchange(parts[1], kind, _flag(body, "durable", True), body.get("alternate_exchange"),
                                    body.get("hash_header"))
            return "/exchanges/{name}", Reply(200, ex.definition())
        if parts[:1] == ["exchanges"] and len(parts) == 3 and parts[2] == "publish" and method == "POST":
            exchange = "" if parts[1] == "amq.default" else parts[1]
            key, payload = body.get("routing_key", ""), body.get("body", "")
            if not isinstance(key, str) or not isinstance(payload, str):
                raise PreconditionFailed("routing_key and body must be strings")
            result = self.channel(channel).basic_publish(exchange, key, payload, Properties.parse(body.get("properties")),
                                                         _flag(body, "mandatory", False))
            return "/exchanges/{name}/publish", Reply(200, result.view())
        if parts[:1] == ["queues"] and len(parts) == 2:
            if method == "PUT":
                q = b.declare_queue(parts[1], _flag(body, "durable", False), _arguments(body))
                return "/queues/{name}", Reply(200, q.stats())
            if method == "GET":
                return "/queues/{name}", Reply(200, b.queue_stats(parts[1]))
            return "/queues/{name}", Reply(200, {"deleted": parts[1], "messages": b.delete_queue(parts[1])})
        if parts[:1] == ["queues"]:
            count = body.get("count", 1)
            if not isinstance(count, int) or isinstance(count, bool) or not 1 <= count <= 100:
                raise PreconditionFailed("count must be an integer from 1 to 100")
            mode = body.get("ack_mode", "manual")
            if mode not in ("manual", "auto"):
                raise PreconditionFailed("ack_mode is 'manual' or 'auto'")
            ch = self.channel(channel)
            out = []
            for _ in range(count):
                d = ch.basic_get(parts[1], auto_ack=(mode == "auto"))
                if d is None:
                    break
                out.append(d.view())
            return "/queues/{name}/get", Reply(200, {"messages": out})
        if parts == ["bindings"]:
            ex, q = body.get("exchange"), body.get("queue")
            key, args = body.get("routing_key", ""), _arguments(body)
            if not isinstance(ex, str) or not isinstance(q, str) or not isinstance(key, str):
                raise PreconditionFailed("exchange, queue and routing_key must be strings")
            if method == "POST":
                b.bind(ex, q, key, args)
                return "/bindings", Reply(201, {"exchange": ex, "queue": q, "routing_key": key, "arguments": args})
            return "/bindings", Reply(200, {"removed": b.unbind(ex, q, key, args)})
        tag = body.get("delivery_tag")  # what is left: ack, nack, reject
        if not isinstance(tag, int) or isinstance(tag, bool) or tag < 0:
            raise PreconditionFailed("delivery_tag must be a non-negative integer")
        requeue, multiple = _flag(body, "requeue", True), _flag(body, "multiple", False)
        ch = self.channel(channel)
        if parts[0] == "ack":
            ch.basic_ack(tag, multiple)
        elif parts[0] == "nack":
            ch.basic_nack(tag, multiple, requeue)
        else:
            ch.basic_reject(tag, requeue)
        return route, Reply(200, {"ok": True})


def _make_handler(api: Api, request_timeout_s: float) -> type[BaseHTTPRequestHandler]:
    ids = itertools.count(1)
    id_lock = threading.Lock()

    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"
        # Headers and body go out in two writes; with Nagle's algorithm on, the body waits for
        # the client's delayed ACK (about 40 ms on Linux) on every keep-alive request.
        disable_nagle_algorithm = True
        # Socket timeout: a client that stops in the middle of a request must not keep its thread for ever.
        timeout = request_timeout_s

        def _read_body(self) -> bytes:
            """The whole request body, or :class:`_Refused` when its end is not certain or too far away."""
            # "Content-Length : 5", a line without a colon or a bare carriage return can end the headers early for the
            # parser (what is left becomes the payload): there may be a body that we do not know of.
            if getattr(self.headers, "get_payload", str)() or any(
                    isinstance(defect, _BROKEN_HEADERS) for defect in getattr(self.headers, "defects", ())):
                raise _Refused(400, "bad_request", "a header line is not of the form 'Name: value'")
            if self.headers.get("Transfer-Encoding") is not None:
                raise _Refused(411, "length_required", "send Content-Length; Transfer-Encoding is not supported")
            lengths = set(self.headers.get_all("Content-Length") or ["0"])
            value = lengths.pop().strip()
            if lengths or not _DIGITS.fullmatch(value):
                raise _Refused(400, "bad_request", "Content-Length must be one non-negative integer")
            value = value.lstrip("0") or "0"
            if len(value) > 12 or int(value) > MAX_BODY_BYTES:
                raise _Refused(413, "too_large", f"the body may have at most {MAX_BODY_BYTES} bytes")
            left, parts = int(value), []
            deadline = time.monotonic() + request_timeout_s
            try:
                while left:
                    self.connection.settimeout(max(deadline - time.monotonic(), 0.001))
                    part = self.rfile.read1(min(left, 65_536))
                    if not part:
                        raise _Refused(400, "bad_request", "the body is shorter than Content-Length")
                    parts.append(part)
                    left -= len(part)
            except TimeoutError:
                raise _Refused(408, "timeout", f"the body did not arrive within {request_timeout_s:g} s") from None
            finally:
                self.connection.settimeout(request_timeout_s)
            return b"".join(parts)

        def _request_id(self, given: str) -> str:
            if _REQUEST_ID.match(given):
                return given
            with id_lock:
                return f"req-{next(ids):06d}"

        def _handle(self, method: str) -> None:
            started = time.perf_counter()
            request_id = self._request_id(self.headers.get("X-Request-ID", ""))
            channel = self.headers.get("X-Channel", "http")
            route, path, content_type, raw, data = "unknown", self.path, "application/json", None, None
            try:
                try:
                    path = urlsplit(self.path).path
                except ValueError:  # such as "http://[": the message shape depends on the Python version
                    path = None
                parts = [unquote(p) for p in (path or "").strip("/").split("/") if p]
                route, _ = match_route(parts)
                data = self._read_body()  # before any answer: a body left unread would be the next request
                if path is None:
                    path = self.path
                    raise PreconditionFailed("the request target is not a valid URL")
                if method == "GET" and parts == ["metrics"]:
                    route, content_type = "/metrics", "text/plain; version=0.0.4; charset=utf-8"
                    raw = api.broker.registry.expose().encode()
                    reply = Reply(200, None)
                else:
                    if not _CHANNEL.match(channel):
                        raise PreconditionFailed("X-Channel must be 1 to 64 letters, digits, '.', '_' or '-'")
                    route, reply = api.handle(method, parts, _parse_json(data), channel)
            except _Refused as err:
                reply = Reply(err.status, {"error": err.error, "message": str(err)})
            except NotFound as err:
                reply = Reply(404, {"error": "not_found", "message": str(err)})
            except Conflict as err:
                reply = Reply(409, {"error": "conflict", "message": str(err)})
            except (PreconditionFailed, UnknownDeliveryTag, ChannelClosed) as err:
                reply = Reply(400, {"error": "bad_request", "message": str(err)})
            except ConnectionBlocked as err:
                reply = Reply(503, {"error": "blocked", "message": str(err)}, [("Retry-After", "1")])
            except BrokerDown as err:
                reply = Reply(503, {"error": "broker_down", "message": str(err)}, [("Retry-After", "1")])
            except Exception as err:  # noqa: BLE001 - answer and log instead of dropping the connection
                log_event(LOGGER, "handler_error", request_id, error=repr(err))
                reply = Reply(500, {"error": "internal", "message": "unexpected error; see the server log"})
            if data is None:
                self.close_connection = True
            body_bytes = raw if raw is not None else _dump(reply.payload)
            duration = time.perf_counter() - started
            # Count before sending: once a client holds its response, the request is already in /metrics.
            api.m_requests.inc(method=method, route=route, status=str(reply.status))
            api.m_latency.observe(duration)
            log_event(LOGGER, "http_request", request_id, method=method, route=route, path=path, status=reply.status,
                      channel=channel, duration_ms=round(duration * 1000, 3))
            self._send(reply, body_bytes, content_type, request_id)
            if data is None:
                self._discard_input()

        def _send(self, reply: Reply, body_bytes: bytes, content_type: str, request_id: str) -> None:
            self.send_response(reply.status)
            self.send_header("Content-Type", content_type)
            self.send_header("Content-Length", str(len(body_bytes)))
            self.send_header("X-Request-ID", request_id)
            if self.close_connection:
                self.send_header("Connection", "close")
            for name, value in reply.headers:
                self.send_header(name, value)
            self.end_headers()
            if self.command != "HEAD":
                self.wfile.write(body_bytes)

        def _discard_input(self) -> None:
            """Throw away what a refused client still sends, for at most 1 s and 8 MiB.

            Closing a socket with unread input resets the connection, and a client that is still
            sending would then see the reset instead of the answer.
            """
            deadline, left = time.monotonic() + 1, 8 * MAX_BODY_BYTES
            try:
                self.connection.shutdown(socket.SHUT_WR)
                while left > 0 and (wait := deadline - time.monotonic()) > 0:
                    self.connection.settimeout(wait)
                    data = self.connection.recv(65_536)
                    if not data:
                        return
                    left -= len(data)
            except OSError:  # the client is gone, or the second is over
                return

        def parse_request(self) -> bool:
            """Refuse HTTP/0.9 (``GET /path`` alone): it has no headers and its answer no status line."""
            ok = super().parse_request()
            if ok and self.request_version == "HTTP/0.9":
                self.send_error(400, "the request line has no HTTP version")
                return False
            return ok

        def send_error(self, code: int, message: str | None = None, explain: str | None = None) -> None:
            """What ``http.server`` refuses by itself (a broken request line, PATCH, HEAD), in this API's shape."""
            self.close_connection = True
            self.request_version = self.protocol_version  # some Python versions assume HTTP/0.9 for a broken line
            unsupported = code == 501  # only then the headers were read
            request_id = self._request_id(self.headers.get("X-Request-ID", "") if unsupported else "")
            reply = Reply(int(code), {"error": "not_implemented" if unsupported else "bad_request",
                                      "message": message or "the request could not be read"})
            api.m_requests.inc(method="other", route="unknown", status=str(reply.status))
            log_event(LOGGER, "http_request", request_id, method="other", route="unknown", status=reply.status)
            self._send(reply, _dump(reply.payload), "application/json", request_id)
            self._discard_input()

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

    def handle_error(self, request: Any, client_address: Any) -> None:
        """Log a handler crash as one JSON line instead of a traceback."""
        log_event(LOGGER, "handler_crashed", None, error=repr(sys.exc_info()[1]))


def make_server(broker: Broker, host: str = "127.0.0.1", port: int = 0,
                request_timeout_s: float = 10) -> ThreadingHTTPServer:
    """Create (not start) a server around ``broker``; ``port=0`` picks a free port."""
    api = Api(broker)
    server = _Server((host, port), _make_handler(api, request_timeout_s))
    server.api = api  # tests reach the channels through it
    return server


def serve_in_background(server: ThreadingHTTPServer, poll_interval: float = 0.05) -> threading.Thread:
    """Run ``serve_forever`` on a daemon thread; a short poll keeps shutdown fast."""
    thread = threading.Thread(target=server.serve_forever, kwargs={"poll_interval": poll_interval}, daemon=True)
    thread.start()
    return thread


def start_ticker(broker: Broker, interval_s: float = 0.1, api: Api | None = None) -> threading.Event:
    """Every ``interval_s``: ``broker.tick()`` (TTL expiry, fsync batches) and close idle channels of ``api``.

    Set the returned event to stop.
    """
    stop = threading.Event()

    def run() -> None:
        while not stop.wait(interval_s):
            try:
                broker.tick()
                if api is not None:
                    api.close_idle_channels()
            except Exception as err:  # noqa: BLE001 - without the ticker no TTL and no retry loop would fire
                log_event(LOGGER, "tick_failed", None, error=repr(err))

    threading.Thread(target=run, daemon=True).start()
    return stop


def demo_broker() -> Broker:
    """What ``make run`` serves: example 1's topology plus a work queue with a retry loop."""
    from amqp_broker.examples import build_routing_topology

    broker = Broker(SystemClock(), memory_high_watermark_bytes=256 * 1024 * 1024)
    build_routing_topology(broker)
    broker.declare_exchange("work.dlx", "fanout")
    # No x-delivery-limit on "work": its dead letters go round this same loop, and without a rejection on
    # the way the broker takes that for a TTL cycle and drops the message (README, section 5).
    broker.declare_queue("work", durable=True, arguments={"x-dead-letter-exchange": "work.dlx"})
    broker.declare_queue("work.retry", durable=True, arguments={
        "x-message-ttl": 5_000, "x-dead-letter-exchange": "", "x-dead-letter-routing-key": "work"})
    broker.bind("work.dlx", "work.retry")
    return broker


if __name__ == "__main__":  # pragma: no cover - manual demo
    logging.basicConfig(level=logging.INFO, format="%(message)s")
    demo = demo_broker()
    srv = make_server(demo, port=DEFAULT_PORT)
    start_ticker(demo, api=srv.api)
    print(f"serving on http://127.0.0.1:{DEFAULT_PORT}: PUT /exchanges/<n>, PUT|GET|DELETE /queues/<n>, "
          "POST /bindings, POST /exchanges/<n>/publish, POST /queues/<n>/get, POST /ack|/nack|/reject, "
          "/overview, /health, /metrics  (Ctrl-C to stop)", flush=True)
    srv.serve_forever()
