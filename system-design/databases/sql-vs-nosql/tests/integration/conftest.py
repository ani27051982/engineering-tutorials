"""Shared fixtures for the integration tests: a real server on a free localhost port.

Author: Animesh Kumar Dubey
"""

import http.client
import json

import pytest

from sqlnosql.clock import FakeClock
from sqlnosql.domain import DAY_MS, DAYS
from sqlnosql.http_api import make_server, serve_in_background
from sqlnosql.service import ShopService


class Client:
    """A tiny HTTP client that returns (status, headers, decoded body)."""

    def __init__(self, port: int) -> None:
        self.port = port

    def call(self, method, path, body=None, headers=None):
        conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=10)
        try:
            data = (body if isinstance(body, bytes) else json.dumps(body).encode()) if body is not None else b""
            conn.request(method, path, body=data, headers={"Content-Length": str(len(data)), **(headers or {})})
            resp = conn.getresponse()
            raw = resp.read()
            ctype = resp.getheader("Content-Type", "")
            out = json.loads(raw) if raw and ctype == "application/json" else raw.decode()
            return resp.status, {k.lower(): v for k, v in resp.getheaders()}, out
        finally:
            conn.close()


@pytest.fixture
def running():
    """A server around a fresh service on a fake clock (day 90); yields (client, service, clock)."""
    clock = FakeClock(DAYS * DAY_MS)
    service = ShopService(clock)
    server = make_server(service)
    serve_in_background(server)
    yield Client(server.server_address[1]), service, clock
    server.shutdown()
    server.server_close()
