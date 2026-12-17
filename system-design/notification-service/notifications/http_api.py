"""HTTP front end for :class:`~notifications.service.NotificationService`.

Routes (JSON in and out):

* ``POST /notifications`` with body ``{"user_id", "template", "variables",
  "channels"?, "priority"?}`` and optional header ``Idempotency-Key``
  -> ``202`` the new notification, ``200`` the original one for a repeated
  key, ``409`` if the key was used for a different request
* ``GET /notifications/<id>`` -> the notification and each channel's status
* ``PUT /users/<id>`` body: profile fields -> ``200`` the profile
* ``POST /users/<id>/opt-outs`` body ``{"channel"?, "category"?}`` -> the user's opt-outs
* ``DELETE /users/<id>/opt-outs`` same body -> the user's opt-outs
* ``POST /worker/run`` -> ``{"processed": n}``: one worker tick
* ``GET /dead-letters`` and ``POST /dead-letters/<job_id>/redrive``
* ``GET /stats``

``202 Accepted`` rather than ``201`` or ``200`` because accepting is all the
request does: delivery happens later, on the worker, and may still fail.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import json
import threading
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any
from urllib.parse import unquote, urlsplit

from notifications.dedup import IdempotencyConflict
from notifications.preferences import UserProfile
from notifications.service import NotificationService


def _make_handler(service: NotificationService) -> type[BaseHTTPRequestHandler]:
    """Build a handler class bound to ``service`` (http.server wants a class)."""

    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"

        def _send(self, status: HTTPStatus, body: Any) -> None:
            payload = json.dumps(body, sort_keys=True).encode()
            self.send_response(status)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(payload)))
            self.end_headers()
            self.wfile.write(payload)

        def _body(self) -> dict:
            body = json.loads(self.rfile.read(int(self.headers.get("Content-Length", "0"))) or b"{}")
            if not isinstance(body, dict):
                raise ValueError("expected a JSON object")
            return body

        def _route(self, method: str) -> None:
            parts = [unquote(p) for p in urlsplit(self.path).path.strip("/").split("/")]
            try:
                if method == "POST" and parts == ["notifications"]:
                    body = self._body()
                    result = service.send(
                        body.get("user_id"), body.get("template"), body.get("variables"),
                        body.get("channels"), body.get("priority", "normal"),
                        self.headers.get("Idempotency-Key"),
                    )
                    self._send(HTTPStatus.OK if result["duplicate"] else HTTPStatus.ACCEPTED, result)
                elif method == "GET" and len(parts) == 2 and parts[0] == "notifications":
                    self._send(HTTPStatus.OK, service.get(parts[1]))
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
                elif method == "GET" and parts == ["dead-letters"]:
                    self._send(HTTPStatus.OK, {"jobs": [j.as_dict() for j in service.dead_letters.jobs()]})
                elif method == "POST" and len(parts) == 3 and parts[0] == "dead-letters" and parts[2] == "redrive":
                    self._send(HTTPStatus.OK, service.redrive(parts[1]))
                elif method == "GET" and parts == ["stats"]:
                    self._send(HTTPStatus.OK, service.stats())
                else:
                    self._send(HTTPStatus.NOT_FOUND, {"error": "unknown route"})
            except IdempotencyConflict as err:
                self._send(HTTPStatus.CONFLICT, {"error": str(err)})
            except KeyError as err:
                self._send(HTTPStatus.NOT_FOUND, {"error": f"not found: {err.args[0]}"})
            except (ValueError, TypeError) as err:  # TemplateError is a ValueError
                self._send(HTTPStatus.BAD_REQUEST, {"error": str(err)})

        def do_GET(self) -> None:  # noqa: N802 - name fixed by http.server
            self._route("GET")

        def do_POST(self) -> None:  # noqa: N802
            self._route("POST")

        def do_PUT(self) -> None:  # noqa: N802
            self._route("PUT")

        def do_DELETE(self) -> None:  # noqa: N802
            self._route("DELETE")

        def log_message(self, format: str, *args: Any) -> None:  # noqa: A002
            """Silence per-request logging to keep test output readable."""

    return Handler


def make_server(service: NotificationService, host: str = "127.0.0.1", port: int = 0) -> ThreadingHTTPServer:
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
    from notifications.templates import sample_registry

    demo = NotificationService(templates=sample_registry())
    demo.preferences.set_profile(UserProfile("ana", email="ana@example.com", phone="+15550100", push_token="tok-ana"))
    srv = make_server(demo, port=8083)
    print("serving on http://127.0.0.1:8083 (POST /notifications, POST /worker/run, GET /stats)  (Ctrl-C to stop)")
    srv.serve_forever()
