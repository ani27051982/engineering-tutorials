"""A real HTTP server on a free port (port 0) in front of a real composition root.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import http.client
import json

import pytest

from bank.adapters.http_api import make_server, serve_in_background
from bank.bootstrap import Config, build


class Client:
    """A keep-alive client that returns (status, parsed body, headers, raw body)."""

    def __init__(self, port: int) -> None:
        self.port = port
        self.conn = http.client.HTTPConnection("127.0.0.1", port, timeout=10)

    def call(self, method, path, body=None, key=None, headers=None, raw_body=None):
        h = {"Content-Type": "application/json", **(headers or {})}
        if key:
            h["Idempotency-Key"] = key
        data = raw_body if raw_body is not None else (json.dumps(body).encode() if body is not None else None)
        self.conn.request(method, path, body=data, headers=h)
        resp = self.conn.getresponse()
        raw = resp.read()
        hdrs = {k.lower(): v for k, v in resp.getheaders()}
        parsed = json.loads(raw) if hdrs.get("content-type") == "application/json" else raw.decode()
        return resp.status, parsed, hdrs, raw

    def close(self):
        self.conn.close()


class Running:
    def __init__(self, app, server):
        self.app, self.server = app, server
        self.port = server.server_address[1]
        self.clients: list[Client] = []

    def client(self) -> Client:
        c = Client(self.port)
        self.clients.append(c)
        return c

    def stop(self):
        for c in self.clients:
            c.close()
        self.server.shutdown()
        self.server.server_close()
        self.app.close()


def start(config: Config, **build_kwargs) -> Running:
    app = build(config, **build_kwargs)
    server = make_server(app)
    serve_in_background(server, poll_interval=0.01)
    return Running(app, server)


@pytest.fixture
def running(tmp_path):
    r = start(Config(store="sqlite", shards=2, sqlite_dir=str(tmp_path), payments="legacy", legacy_base_ms=1.0,
                     legacy_tail_ms=0.0))
    yield r
    r.stop()


@pytest.fixture
def api(running):
    c = running.client()
    c.call("POST", "/accounts", {"id": "alice", "owner": "Alice", "currency": "USD", "opening_balance": 10_000})
    c.call("POST", "/accounts", {"id": "bob", "owner": "Bob", "currency": "USD", "opening_balance": 500})
    c.call("POST", "/accounts", {"id": "carol", "owner": "Carol", "currency": "EUR"})
    return c
