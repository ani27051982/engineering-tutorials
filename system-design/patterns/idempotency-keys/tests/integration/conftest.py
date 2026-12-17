"""Shared fixtures for the integration tests: a real server on a free localhost port.

Author: Animesh Kumar Dubey
"""

import http.client
import json

import pytest

from idempotency import ExternalRail, FakeClock, TransferService
from idempotency.http_api import make_server, serve_in_background


class Client:
    """A tiny HTTP client that returns (status, headers, raw body bytes)."""

    def __init__(self, port: int) -> None:
        self.port = port

    def call(self, method, path, body=None, client="acme", key=None, raw=None, headers=None):
        conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=10)
        h = {"Content-Type": "application/json", **(headers or {})}
        if client:
            h["X-Client-Id"] = client
        if key is not None:
            h["Idempotency-Key"] = key
        data = raw if raw is not None else (json.dumps(body).encode() if body is not None else None)
        try:
            conn.request(method, path, body=data, headers=h)
            resp = conn.getresponse()
            return resp.status, {k.lower(): v for k, v in resp.getheaders()}, resp.read()
        finally:
            conn.close()


@pytest.fixture
def running():
    """A server around a service on a fake clock; yields (client, service, clock)."""
    clock = FakeClock(1_700_000_000_000)
    service = TransferService(rail=ExternalRail(), clock=clock, lease_ms=5_000)
    service.put_account("acme", "acc-1", 100_000)
    server = make_server(service)
    serve_in_background(server)
    yield Client(server.server_address[1]), service, clock
    server.shutdown()
    server.server_close()
