"""Shared fixtures for the integration tests: a real server on a free localhost port.

Author: Animesh Kumar Dubey
"""

import http.client
import json

import pytest

from latency import Config, FakeClock, LatencyService
from latency.http_api import make_server, serve_in_background


class Client:
    """A tiny HTTP client that returns (status, headers, decoded body)."""

    def __init__(self, port: int) -> None:
        self.port = port

    def call(self, method, path, body=None, headers=None, raw=None):
        conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=10)
        try:
            data = raw if raw is not None else (b"" if body is None else json.dumps(body).encode())
            conn.request(method, path, body=data,
                         headers={"Content-Length": str(len(data)), "Content-Type": "application/json",
                                  **(headers or {})})
            resp = conn.getresponse()
            payload = resp.read()
            ctype = resp.getheader("Content-Type", "")
            decoded = json.loads(payload) if ctype == "application/json" else payload.decode()
            return resp.status, {k.lower(): v for k, v in resp.getheaders()}, decoded
        finally:
            conn.close()


@pytest.fixture
def make_running():
    """Factory: a server around a service on a fake clock; returns (client, service, clock)."""
    servers = []

    def start(**cfg):
        clock = FakeClock(1_000_000)
        service = LatencyService(clock, Config(**cfg))
        server = make_server(service)
        serve_in_background(server)
        servers.append(server)
        client = Client(server.server_address[1])
        client.server = server
        return client, service, clock

    yield start
    for server in servers:
        server.shutdown()
        server.server_close()


@pytest.fixture
def running(make_running):
    """The default service (8 shards, 10 s slots, 2 significant digits)."""
    return make_running()
