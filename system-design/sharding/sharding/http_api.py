"""HTTP front end for :class:`~sharding.store.ShardedKeyValueStore`.

Routes (JSON in and out):

* ``GET /kv/<key>``     -> ``{"key", "value", "shard"}`` or 404
* ``PUT /kv/<key>``     body ``{"value": ...}`` -> ``{"key", "value", "shard"}``
* ``DELETE /kv/<key>``  -> ``{"deleted": bool}``
* ``GET /shards``       -> keys per shard and whether a migration is running

In production this layer is the "query router" (``mongos`` in MongoDB, VTGate
in Vitess): clients talk to it and never need to know the shard layout, which
is what lets operators reshard without changing clients.

Limits and error handling (body size, timeouts, bad requests) are in
:mod:`sharding.http_base`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import json
import threading
from http import HTTPStatus
from http.server import ThreadingHTTPServer
from typing import Any

from sharding.http_base import SafeHandler, decode_key, parse_value
from sharding.store import ShardedKeyValueStore

_MISSING = object()


def _make_handler(store: ShardedKeyValueStore) -> type[SafeHandler]:
    """Build a handler class bound to ``store`` (http.server wants a class)."""

    class Handler(SafeHandler):
        def send_json(self, route: str, status: int, body: Any) -> None:
            self.write_answer(status, "application/json", json.dumps(body, sort_keys=True).encode(), {})

        def route(self, method: str, path: str, query: str, body: bytes) -> None:
            key = decode_key(path)
            if method == "GET" and path == "/shards":
                self.send_json("shards", HTTPStatus.OK,
                               {"shards": store.distribution(), "migrating": store.migrating})
            elif key is None or method == "POST":
                self.send_json("unknown", HTTPStatus.NOT_FOUND, {"error": "unknown route"})
            elif method == "GET":
                value = store.get(key, _MISSING)
                if value is _MISSING:
                    self.send_json("kv", HTTPStatus.NOT_FOUND, {"error": "no such key", "key": key})
                else:
                    self.send_json("kv", HTTPStatus.OK, {"key": key, "value": value, "shard": store.owner(key)})
            elif method == "PUT":
                value = parse_value(body)
                self.send_json("kv", HTTPStatus.OK, {"key": key, "value": value, "shard": store.put(key, value)})
            else:
                self.send_json("kv", HTTPStatus.OK, {"deleted": store.delete(key)})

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
