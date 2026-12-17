"""HTTP front end for :class:`~sharding.store.ShardedKeyValueStore`.

Routes (JSON in and out):

* ``GET /kv/<key>``     -> ``{"key", "value", "shard"}`` or 404
* ``PUT /kv/<key>``     body ``{"value": ...}`` -> ``{"key", "value", "shard"}``
* ``DELETE /kv/<key>``  -> ``{"deleted": bool}``
* ``GET /shards``       -> keys per shard and whether a migration is running

In production this layer is the "query router" (``mongos`` in MongoDB, VTGate
in Vitess): clients talk to it and never need to know the shard layout, which
is what lets operators reshard without changing clients.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import json
import threading
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any
from urllib.parse import unquote

from sharding.store import ShardedKeyValueStore

_MISSING = object()


def _make_handler(store: ShardedKeyValueStore) -> type[BaseHTTPRequestHandler]:
    """Build a handler class bound to ``store`` (http.server wants a class)."""

    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"

        def _send(self, status: HTTPStatus, body: Any) -> None:
            payload = json.dumps(body, sort_keys=True).encode()
            self.send_response(status)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(payload)))
            self.end_headers()
            self.wfile.write(payload)

        def _key(self) -> str | None:
            prefix = "/kv/"
            if self.path.startswith(prefix) and len(self.path) > len(prefix):
                return unquote(self.path[len(prefix) :])
            return None

        def do_GET(self) -> None:  # noqa: N802 - name fixed by http.server
            if self.path == "/shards":
                self._send(HTTPStatus.OK, {"shards": store.distribution(), "migrating": store.migrating})
                return
            key = self._key()
            if key is None:
                self._send(HTTPStatus.NOT_FOUND, {"error": "unknown route"})
                return
            value = store.get(key, _MISSING)
            if value is _MISSING:
                self._send(HTTPStatus.NOT_FOUND, {"error": "no such key", "key": key})
            else:
                self._send(HTTPStatus.OK, {"key": key, "value": value, "shard": store.owner(key)})

        def do_PUT(self) -> None:  # noqa: N802
            key = self._key()
            if key is None:
                self._send(HTTPStatus.NOT_FOUND, {"error": "unknown route"})
                return
            try:
                body = json.loads(self.rfile.read(int(self.headers.get("Content-Length", "0"))) or b"{}")
                value = body["value"]
            except (ValueError, KeyError, TypeError):
                self._send(HTTPStatus.BAD_REQUEST, {"error": 'expected {"value": ...}'})
                return
            shard = store.put(key, value)
            self._send(HTTPStatus.OK, {"key": key, "value": value, "shard": shard})

        def do_DELETE(self) -> None:  # noqa: N802
            key = self._key()
            if key is None:
                self._send(HTTPStatus.NOT_FOUND, {"error": "unknown route"})
                return
            self._send(HTTPStatus.OK, {"deleted": store.delete(key)})

        def log_message(self, format: str, *args: Any) -> None:  # noqa: A002
            """Silence per-request logging to keep test output readable."""

    return Handler


def make_server(store: ShardedKeyValueStore, host: str = "127.0.0.1", port: int = 0) -> ThreadingHTTPServer:
    """Create (not start) a server; ``port=0`` picks a free port."""
    server = ThreadingHTTPServer((host, port), _make_handler(store))
    server.daemon_threads = True
    return server


def serve_in_background(server: ThreadingHTTPServer, poll_interval: float = 0.05) -> threading.Thread:
    """Run ``serve_forever`` on a daemon thread; a short poll keeps shutdown fast."""
    thread = threading.Thread(target=server.serve_forever, kwargs={"poll_interval": poll_interval}, daemon=True)
    thread.start()
    return thread


if __name__ == "__main__":  # pragma: no cover - manual demo
    from sharding.consistent_hash import ConsistentHashRing

    srv = make_server(ShardedKeyValueStore(ConsistentHashRing(["db-a", "db-b", "db-c"])), port=18006)
    print("serving on http://127.0.0.1:18006/kv/<key> and /shards  (Ctrl-C to stop)")
    srv.serve_forever()
