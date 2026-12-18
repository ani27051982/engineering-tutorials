"""Shared fixtures for the integration tests: a real server on a free localhost port.

Author: Animesh Kumar Dubey
"""

import http.client
import json

import pytest

from scaling.clock import FakeClock
from scaling.http_api import build_service, make_server, serve_in_background


class Client:
    """A tiny HTTP client that returns (status, headers with lower-case names, parsed or raw body)."""

    def __init__(self, port: int) -> None:
        self.port = port

    def call(self, method, path, body=None, headers=None, raw=None):
        conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=10)
        data = raw if raw is not None else (json.dumps(body).encode() if body is not None else None)
        try:
            conn.request(method, path, body=data, headers={"Content-Type": "application/json", **(headers or {})})
            resp = conn.getresponse()
            payload = resp.read()
            heads = {k.lower(): v for k, v in resp.getheaders()}
            if heads.get("content-type") == "application/json":
                payload = json.loads(payload)
            return resp.status, heads, payload
        finally:
            conn.close()

    def put(self, pid, stock=10, price=500, name=None):
        return self.call("PUT", f"/products/{pid}", {"name": name or pid, "price_cents": price, "stock": stock})

    def order(self, *items, headers=None):
        return self.call("POST", "/orders", {"items": [{"product_id": p, "qty": q} for p, q in items]}, headers)


@pytest.fixture
def running():
    """A server on a fake clock (replicas 50 and 200 ms behind); yields (client, service, clock)."""
    clock = FakeClock(1_700_000_000_000)
    service = build_service(clock=clock, stripes=16, replica_lags_ms=(50.0, 200.0), cache_ttl_ms=1_000.0)
    server = make_server(service)
    serve_in_background(server)
    yield Client(server.server_address[1]), service, clock
    server.shutdown()
    server.server_close()
