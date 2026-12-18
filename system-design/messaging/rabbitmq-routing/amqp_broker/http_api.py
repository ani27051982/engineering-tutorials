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
own, so that ``multiple`` acks only its own deliveries.

Errors: 404 unknown exchange, queue or route; 400 bad request or argument,
or an unknown delivery tag; 409 a redeclaration with other settings; 503
with ``Retry-After: 1`` while the memory alarm blocks publishers.

Every response carries ``X-Request-ID`` (the caller's if it is short and
plain, otherwise a new ``req-000001``) and every request writes one JSON log
line with it.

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
from urllib.parse import unquote, urlsplit

from amqp_broker.broker import Broker, Channel
from amqp_broker.clock import SystemClock
from amqp_broker.metrics import log_event
from amqp_broker.model import (
    BrokerDown,
    Conflict,
    ConnectionBlocked,
    NotFound,
    PreconditionFailed,
    Properties,
    UnknownDeliveryTag,
)

#: Port used by ``make run`` and ``make run-all`` (assigned to this lesson).
DEFAULT_PORT = 18127

LOGGER = logging.getLogger("amqp_broker.http")

_REQUEST_ID = re.compile(r"^[A-Za-z0-9._-]{1,64}$")
_CHANNEL = re.compile(r"^[A-Za-z0-9._-]{1,64}$")


@dataclass
class Reply:
    status: int
    payload: Any
    headers: list[tuple[str, str]] = field(default_factory=list)


def _dump(payload: Any) -> bytes:
    return json.dumps(payload, sort_keys=True, separators=(",", ":"), default=str).encode()


class Api:
    """The routes, independent of the socket handling (so tests can call it directly too)."""

    def __init__(self, broker: Broker) -> None:
        """Serve ``broker``; HTTP requests and their latency are counted in its registry."""
        self.broker = broker
        self.channels: dict[str, Channel] = {}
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
                ch = self.broker.channel()
                ch.confirm_select()
                self.channels[name] = ch
            return ch

    def handle(self, method: str, parts: list[str], body: dict[str, Any], channel: str) -> tuple[str, Reply]:
        """Route one request; returns (route template, reply)."""
        b = self.broker
        if method == "GET" and parts == ["health"]:
            return "/health", Reply(200, {"status": "ok" if b.alive else "down"})
        if method == "GET" and parts == ["overview"]:
            return "/overview", Reply(200, b.overview())
        if parts[:1] == ["exchanges"] and len(parts) == 2 and method == "PUT":
            kind = body.get("type")
            if not isinstance(kind, str):
                raise PreconditionFailed("type is required")
            ex = b.declare_exchange(parts[1], kind, bool(body.get("durable", True)), body.get("alternate_exchange"),
                                    body.get("hash_header"))
            return "/exchanges/{name}", Reply(200, ex.definition())
        if parts[:1] == ["exchanges"] and len(parts) == 3 and parts[2] == "publish" and method == "POST":
            exchange = "" if parts[1] == "amq.default" else parts[1]
            key, payload = body.get("routing_key", ""), body.get("body", "")
            if not isinstance(key, str) or not isinstance(payload, str):
                raise PreconditionFailed("routing_key and body must be strings")
            result = self.channel(channel).basic_publish(exchange, key, payload, Properties.parse(body.get("properties")),
                                                         bool(body.get("mandatory", False)))
            return "/exchanges/{name}/publish", Reply(200, result.view())
        if parts[:1] == ["queues"] and len(parts) == 2:
            if method == "PUT":
                args = body.get("arguments") or {}
                if not isinstance(args, dict):
                    raise PreconditionFailed("arguments must be an object")
                q = b.declare_queue(parts[1], bool(body.get("durable", False)), args)
                return "/queues/{name}", Reply(200, q.stats())
            if method == "GET":
                return "/queues/{name}", Reply(200, b.queue_stats(parts[1]))
            if method == "DELETE":
                return "/queues/{name}", Reply(200, {"deleted": parts[1], "messages": b.delete_queue(parts[1])})
        if parts[:1] == ["queues"] and len(parts) == 3 and parts[2] == "get" and method == "POST":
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
        if parts == ["bindings"] and method in ("POST", "DELETE"):
            ex, q = body.get("exchange"), body.get("queue")
            key, args = body.get("routing_key", ""), body.get("arguments") or {}
            if not isinstance(ex, str) or not isinstance(q, str) or not isinstance(key, str):
                raise PreconditionFailed("exchange, queue and routing_key must be strings")
            if method == "POST":
                b.bind(ex, q, key, args)
                return "/bindings", Reply(201, {"exchange": ex, "queue": q, "routing_key": key, "arguments": args})
            return "/bindings", Reply(200, {"removed": b.unbind(ex, q, key, args)})
        if len(parts) == 1 and parts[0] in ("ack", "nack", "reject") and method == "POST":
            tag = body.get("delivery_tag")
            if not isinstance(tag, int) or isinstance(tag, bool) or tag < 0:
                raise PreconditionFailed("delivery_tag must be a non-negative integer")
            ch = self.channel(channel)
            requeue = bool(body.get("requeue", True))
            if parts[0] == "ack":
                ch.basic_ack(tag, bool(body.get("multiple", False)))
            elif parts[0] == "nack":
                ch.basic_nack(tag, bool(body.get("multiple", False)), requeue)
            else:
                ch.basic_reject(tag, requeue)
            return "/" + parts[0], Reply(200, {"ok": True})
        if parts[:1] in (["exchanges"], ["queues"], ["bindings"], ["ack"], ["nack"], ["reject"]):
            return "/" + parts[0], Reply(405, {"error": "method not allowed"})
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
            if _REQUEST_ID.match(given):
                request_id = given
            else:
                with id_lock:
                    request_id = f"req-{next(ids):06d}"
            channel = self.headers.get("X-Channel", "http")
            path = urlsplit(self.path).path
            parts = [unquote(p) for p in path.strip("/").split("/") if p]
            route = "unknown"
            content_type = "application/json"
            raw = None
            try:
                if method == "GET" and parts == ["metrics"]:
                    route, content_type = "/metrics", "text/plain; version=0.0.4; charset=utf-8"
                    raw = api.broker.registry.expose().encode()
                    reply = Reply(200, None)
                else:
                    if not _CHANNEL.match(channel):
                        raise PreconditionFailed("X-Channel must be 1 to 64 letters, digits, '.', '_' or '-'")
                    length = int(self.headers.get("Content-Length", "0") or 0)
                    data = self.rfile.read(length) if length else b""
                    try:
                        body = json.loads(data or b"{}")
                    except (ValueError, UnicodeDecodeError):
                        raise PreconditionFailed("body is not valid JSON") from None
                    if not isinstance(body, dict):
                        raise PreconditionFailed("body must be a JSON object")
                    route, reply = api.handle(method, parts, body, channel)
            except NotFound as err:
                reply = Reply(404, {"error": "not_found", "message": str(err)})
            except Conflict as err:
                reply = Reply(409, {"error": "conflict", "message": str(err)})
            except (PreconditionFailed, UnknownDeliveryTag) as err:
                reply = Reply(400, {"error": "bad_request", "message": str(err)})
            except ConnectionBlocked as err:
                reply = Reply(503, {"error": "blocked", "message": str(err)}, [("Retry-After", "1")])
            except BrokerDown as err:
                reply = Reply(503, {"error": "broker_down", "message": str(err)}, [("Retry-After", "1")])
            except Exception as err:  # noqa: BLE001 - answer and log instead of dropping the connection
                log_event(LOGGER, "handler_error", request_id, error=repr(err))
                reply = Reply(500, {"error": "internal", "message": "unexpected error; see the server log"})
            if route == "unknown" and parts[:1] in (["exchanges"], ["queues"]) and len(parts) in (2, 3):
                route = "/" + parts[0] + "/{name}" + ("/" + parts[2] if len(parts) == 3 else "")
            body_bytes = raw if raw is not None else _dump(reply.payload)
            duration = time.perf_counter() - started
            # Count before sending: once a client holds its response, the request is already in /metrics.
            api.m_requests.inc(method=method, route=route, status=str(reply.status))
            api.m_latency.observe(duration)
            log_event(LOGGER, "http_request", request_id, method=method, route=route, path=path, status=reply.status,
                      channel=channel, duration_ms=round(duration * 1000, 3))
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

    def handle_error(self, request: Any, client_address: Any) -> None:
        """Log a handler crash as one JSON line instead of a traceback."""
        log_event(LOGGER, "handler_crashed", None, error=repr(sys.exc_info()[1]))


def make_server(broker: Broker, host: str = "127.0.0.1", port: int = 0) -> ThreadingHTTPServer:
    """Create (not start) a server around ``broker``; ``port=0`` picks a free port."""
    api = Api(broker)
    server = _Server((host, port), _make_handler(api))
    server.api = api  # tests reach the channels through it
    return server


def serve_in_background(server: ThreadingHTTPServer, poll_interval: float = 0.05) -> threading.Thread:
    """Run ``serve_forever`` on a daemon thread; a short poll keeps shutdown fast."""
    thread = threading.Thread(target=server.serve_forever, kwargs={"poll_interval": poll_interval}, daemon=True)
    thread.start()
    return thread


def start_ticker(broker: Broker, interval_s: float = 0.1) -> threading.Event:
    """Call ``broker.tick()`` every ``interval_s`` (TTL expiry, fsync batches); set the event to stop."""
    stop = threading.Event()

    def run() -> None:
        while not stop.wait(interval_s):
            broker.tick()

    threading.Thread(target=run, daemon=True).start()
    return stop


def demo_broker() -> Broker:
    """What ``make run`` serves: example 1's topology plus a work queue with a retry loop."""
    from amqp_broker.examples import build_routing_topology

    broker = Broker(SystemClock(), memory_high_watermark_bytes=256 * 1024 * 1024)
    build_routing_topology(broker)
    broker.declare_exchange("work.dlx", "fanout")
    broker.declare_queue("work", durable=True, arguments={"x-dead-letter-exchange": "work.dlx",
                                                          "x-delivery-limit": 5})
    broker.declare_queue("work.retry", durable=True, arguments={
        "x-message-ttl": 5_000, "x-dead-letter-exchange": "", "x-dead-letter-routing-key": "work"})
    broker.bind("work.dlx", "work.retry")
    return broker


if __name__ == "__main__":  # pragma: no cover - manual demo
    logging.basicConfig(level=logging.INFO, format="%(message)s")
    demo = demo_broker()
    start_ticker(demo)
    srv = make_server(demo, port=DEFAULT_PORT)
    print(f"serving on http://127.0.0.1:{DEFAULT_PORT}: PUT /exchanges/<n>, PUT|GET|DELETE /queues/<n>, "
          "POST /bindings, POST /exchanges/<n>/publish, POST /queues/<n>/get, POST /ack|/nack|/reject, "
          "/overview, /health, /metrics  (Ctrl-C to stop)", flush=True)
    srv.serve_forever()
