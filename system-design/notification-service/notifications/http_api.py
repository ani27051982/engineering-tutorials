"""HTTP front end for :class:`~notifications.service.NotificationService`.

Routes (JSON in and out):

* ``POST /notifications`` with body ``{"user_id", "template", "variables",
  "channels"?, "priority"?}`` and optional header ``Idempotency-Key``
  -> ``202`` the new notification, ``200`` the original one for a repeated
  key, ``409`` if the key was used for a different request
* ``GET /notifications/<id>`` -> the notification and each channel's status
* ``GET /notifications/<id>/receipts`` -> the delivery receipt per channel
* ``PUT /users/<id>`` body: profile fields -> ``200`` the profile
* ``POST /users/<id>/opt-outs`` body ``{"channel"?, "category"?}`` -> the user's opt-outs
* ``DELETE /users/<id>/opt-outs`` same body -> the user's opt-outs
* ``POST /worker/run`` -> ``{"processed": n}``: one worker tick
* ``POST /receipts`` body ``{"provider", "provider_message_id", "status",
  "event_at"?, "callback_id"?}`` -> ``{"result": "applied" | "duplicate" |
  "stale" | "parked"}``: the providers' delivery-status webhook
  (``provider`` is the channel whose provider account calls it)
* ``GET /dead-letters`` and ``POST /dead-letters/<job_id>/redrive``
* ``GET /stats`` (JSON) and ``GET /metrics`` (Prometheus text format)

``202 Accepted`` rather than ``201`` or ``200`` because accepting is all the
request does: delivery happens later, on the worker, and may still fail.

Every response carries an ``X-Request-ID`` header (the caller's own, or a new
one) and every request writes one JSON log line with that id, the route, the
status and the duration; ``POST /notifications`` also logs the notification
id, so a support ticket ("my code never came") can be followed from the
caller's request id to the notification and its receipts.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import itertools
import json
import logging
import re
import threading
import time
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any
from urllib.parse import unquote, urlsplit

from notifications.dedup import IdempotencyConflict
from notifications.metrics import Registry, log_event
from notifications.preferences import UserProfile
from notifications.providers import STATE_VALUE
from notifications.receipts import dedup_key
from notifications.service import STATUSES, NotificationService

#: Port used by ``make run`` and ``make run-all`` (assigned to this lesson).
DEFAULT_PORT = 18013

LOGGER = logging.getLogger("notifications.http")

_REQUEST_ID = re.compile(r"^[A-Za-z0-9._-]{1,64}$")

#: Seconds; from 1 ms to 10 s.
HTTP_BUCKETS = (0.001, 0.0025, 0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 0.5, 1.0, 2.5, 10.0)
#: Seconds from accepted to handed to a provider (quiet hours can make it hours).
DELIVERY_BUCKETS = (0.1, 0.5, 1, 5, 30, 60, 300, 3_600, 6 * 3_600, 12 * 3_600)


def register_metrics(service: NotificationService, registry: Registry) -> dict:
    """Add the service's metrics to ``registry``; return the ones the handler updates."""
    requests = registry.counter("http_requests_total", "HTTP requests by method, route and status",
                                ("method", "route", "status"))
    duration = registry.histogram("http_request_duration_seconds", "HTTP request latency", HTTP_BUCKETS)
    delivery = registry.histogram("notification_delivery_latency_seconds",
                                  "From accepted to handed to a provider, on the service clock", DELIVERY_BUCKETS)
    sends = registry.counter("notification_sends_total", "Messages handed to a provider",
                             ("channel", "priority"))

    def observe(job, sent_at: int) -> None:
        created_at = service.get(job.message.notification_id)["created_at"]
        delivery.observe(max(0, sent_at - created_at) / 1_000)
        sends.inc(channel=job.message.channel.value, priority=job.priority.name.lower())

    service.observers.append(observe)

    def deliveries() -> dict:
        counts = service.stats()["deliveries"]
        return {(s,): counts[s] for s in STATUSES}

    registry.gauge("notification_deliveries", "Deliveries by current status", ("status",), fn=deliveries)
    registry.gauge("notification_queue_depth", "Jobs waiting in the delivery queue",
                   fn=lambda: len(service.queue))
    registry.gauge("notification_dead_letters", "Jobs parked in the dead letter queue",
                   fn=lambda: len(service.dead_letters))
    registry.counter("provider_attempts_total", "Calls made to the providers of each channel", ("channel",),
                     fn=lambda: {(c.value,): p.attempts for c, p in service.providers.items()})
    registry.counter("receipt_callbacks_total", "Provider callbacks by result", ("result",),
                     fn=lambda: {(k,): v for k, v in service.receipts.counts.items()})

    def breakers() -> dict:
        out = {}
        now = service.clock.now_ms()
        for p in service.providers.values():
            router = getattr(p, "router", None)
            if router is None:
                continue
            for name, st in router.providers.items():
                if st.breaker is not None:
                    out[(name,)] = STATE_VALUE[st.breaker.state(now)]
        return out

    registry.gauge("provider_breaker_state", "Circuit breaker per provider: 0 closed, 1 half-open, 2 open",
                   ("provider",), fn=breakers)
    return {"requests": requests, "duration": duration}


def route_of(parts: list[str]) -> str:
    """The route template of a path, so metric labels do not grow with every id."""
    if parts in (["notifications"], ["stats"], ["metrics"], ["receipts"], ["dead-letters"], ["worker", "run"]):
        return "/" + "/".join(parts)
    templates = {
        (2, "notifications", None): "/notifications/{id}",
        (3, "notifications", "receipts"): "/notifications/{id}/receipts",
        (2, "users", None): "/users/{id}",
        (3, "users", "opt-outs"): "/users/{id}/opt-outs",
        (3, "dead-letters", "redrive"): "/dead-letters/{id}/redrive",
    }
    return templates.get((len(parts), parts[0], parts[2] if len(parts) == 3 else None), "unknown")


def _make_handler(service: NotificationService, registry: Registry, handles: dict) -> type[BaseHTTPRequestHandler]:
    """Build a handler class bound to ``service`` (http.server wants a class)."""
    ids = itertools.count(1)
    id_lock = threading.Lock()

    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"
        # Without this, Nagle's algorithm delays small keep-alive responses by about 40 ms.
        disable_nagle_algorithm = True

        def _send(self, status: HTTPStatus, body: Any, content_type: str = "application/json") -> None:
            payload = body.encode() if isinstance(body, str) else json.dumps(body, sort_keys=True).encode()
            self._status = int(status)
            self.send_response(status)
            self.send_header("Content-Type", content_type)
            self.send_header("Content-Length", str(len(payload)))
            self.send_header("X-Request-ID", self._request_id)
            self.end_headers()
            self.wfile.write(payload)

        def _body(self) -> dict:
            body = json.loads(self.rfile.read(int(self.headers.get("Content-Length", "0"))) or b"{}")
            if not isinstance(body, dict):
                raise ValueError("expected a JSON object")
            return body

        def _route(self, method: str) -> None:
            # Per-request state lives on this handler instance (one per connection, used by one
            # thread at a time), never on the server or a shared context.
            started = time.perf_counter()
            given = self.headers.get("X-Request-ID", "")
            if _REQUEST_ID.match(given):
                self._request_id = given
            else:
                with id_lock:
                    self._request_id = f"req-{next(ids):06d}"
            self._status = 500
            self._extra: dict = {}
            parts = [unquote(p) for p in urlsplit(self.path).path.strip("/").split("/")]
            route = route_of(parts)
            try:
                self._dispatch(method, parts)
            except IdempotencyConflict as err:
                self._send(HTTPStatus.CONFLICT, {"error": str(err), "request_id": self._request_id})
            except KeyError as err:
                self._send(HTTPStatus.NOT_FOUND, {"error": f"not found: {err.args[0]}",
                                                  "request_id": self._request_id})
            except (ValueError, TypeError) as err:  # TemplateError is a ValueError
                self._send(HTTPStatus.BAD_REQUEST, {"error": str(err), "request_id": self._request_id})
            finally:
                elapsed = time.perf_counter() - started
                handles["requests"].inc(method=method, route=route, status=str(self._status))
                handles["duration"].observe(elapsed)
                log_event(LOGGER, "http_request", self._request_id, method=method, route=route,
                          status=self._status, duration_ms=round(elapsed * 1_000, 3), **self._extra)

        def _dispatch(self, method: str, parts: list[str]) -> None:
            if method == "POST" and parts == ["notifications"]:
                body = self._body()
                result = service.send(
                    body.get("user_id"), body.get("template"), body.get("variables"),
                    body.get("channels"), body.get("priority", "normal"),
                    self.headers.get("Idempotency-Key"),
                )
                self._extra = {"notification_id": result["notification_id"], "duplicate": result["duplicate"]}
                self._send(HTTPStatus.OK if result["duplicate"] else HTTPStatus.ACCEPTED, result)
            elif method == "GET" and len(parts) == 2 and parts[0] == "notifications":
                self._send(HTTPStatus.OK, service.get(parts[1]))
            elif method == "GET" and len(parts) == 3 and parts[0] == "notifications" and parts[2] == "receipts":
                record = service.get(parts[1])
                out = {}
                for channel in record["deliveries"]:
                    rec = service.receipts.get(dedup_key(parts[1], channel))
                    out[channel] = rec.as_dict() if rec else None
                self._send(HTTPStatus.OK, {"notification_id": parts[1], "receipts": out})
            elif method == "PUT" and len(parts) == 2 and parts[0] == "users":
                profile = UserProfile(user_id=parts[1], **self._body())
                service.preferences.set_profile(profile)
                self._send(HTTPStatus.OK, profile.as_dict())
            elif method in ("POST", "DELETE") and len(parts) == 3 and parts[0] == "users" \
                    and parts[2] == "opt-outs":
                body = self._body()
                service.preferences.profile(parts[1])  # 404 for unknown users
                if method == "POST":
                    service.preferences.opt_out(parts[1], body.get("channel"), body.get("category"))
                else:
                    service.preferences.opt_in(parts[1], body.get("channel"), body.get("category"))
                self._send(HTTPStatus.OK, {"opt_outs": service.preferences.opt_outs(parts[1])})
            elif method == "POST" and parts == ["worker", "run"]:
                self._send(HTTPStatus.OK, {"processed": service.process_due()})
            elif method == "POST" and parts == ["receipts"]:
                body = self._body()
                for name in ("provider", "provider_message_id", "status"):
                    if not isinstance(body.get(name), str):
                        raise ValueError(f"{name} is required")
                result = service.receipts.on_callback(
                    body["provider"], body["provider_message_id"], body["status"],
                    float(body.get("event_at", service.clock.now_ms())), body.get("callback_id"))
                self._extra = {"receipt": result, "provider_message_id": body["provider_message_id"]}
                self._send(HTTPStatus.OK, {"result": result})
            elif method == "GET" and parts == ["dead-letters"]:
                self._send(HTTPStatus.OK, {"jobs": [j.as_dict() for j in service.dead_letters.jobs()]})
            elif method == "POST" and len(parts) == 3 and parts[0] == "dead-letters" and parts[2] == "redrive":
                self._send(HTTPStatus.OK, service.redrive(parts[1]))
            elif method == "GET" and parts == ["stats"]:
                self._send(HTTPStatus.OK, service.stats())
            elif method == "GET" and parts == ["metrics"]:
                self._send(HTTPStatus.OK, registry.expose(), "text/plain; version=0.0.4; charset=utf-8")
            else:
                self._send(HTTPStatus.NOT_FOUND, {"error": "unknown route", "request_id": self._request_id})

        def do_GET(self) -> None:  # noqa: N802 - name fixed by http.server
            self._route("GET")

        def do_POST(self) -> None:  # noqa: N802
            self._route("POST")

        def do_PUT(self) -> None:  # noqa: N802
            self._route("PUT")

        def do_DELETE(self) -> None:  # noqa: N802
            self._route("DELETE")

        def log_message(self, format: str, *args: Any) -> None:  # noqa: A002
            """Silence http.server's own access log: log_event writes the structured one."""

    return Handler


def make_server(service: NotificationService, host: str = "127.0.0.1", port: int = 0,
                registry: Registry | None = None) -> ThreadingHTTPServer:
    """Create (not start) a server; ``port=0`` picks a free port. ``server.registry`` holds the metrics."""
    registry = registry if registry is not None else Registry()
    handles = register_metrics(service, registry)
    server = ThreadingHTTPServer((host, port), _make_handler(service, registry, handles))
    server.daemon_threads = True
    server.registry = registry
    return server


def serve_in_background(server: ThreadingHTTPServer, poll_interval: float = 0.05) -> threading.Thread:
    """Run ``serve_forever`` on a daemon thread; a short poll keeps shutdown fast."""
    thread = threading.Thread(target=server.serve_forever, kwargs={"poll_interval": poll_interval}, daemon=True)
    thread.start()
    return thread


if __name__ == "__main__":  # pragma: no cover - manual demo
    from notifications.templates import sample_registry

    logging.basicConfig(level=logging.INFO, format="%(message)s")
    demo = NotificationService(templates=sample_registry())
    demo.preferences.set_profile(UserProfile("ana", email="ana@example.com", phone="+15550100", push_token="tok-ana"))
    srv = make_server(demo, port=DEFAULT_PORT)
    print(f"serving on http://127.0.0.1:{DEFAULT_PORT} (POST /notifications, POST /worker/run, GET /stats, "
          "GET /metrics)  (Ctrl-C to stop)", flush=True)
    srv.serve_forever()
