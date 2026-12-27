"""Shared fixtures for the integration tests: a real server on a free localhost port.

Author: Animesh Kumar Dubey
"""

import http.client
import json

import pytest

from hotkeys import Config, FakeClock, HotKeyService
from hotkeys.http_api import make_server, serve_in_background


class Client:
    """A tiny HTTP client that returns (status, headers, decoded body)."""

    def __init__(self, port: int) -> None:
        self.port = port

    def call(self, method, path, headers=None):
        conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=10)
        try:
            conn.request(method, path, headers={"Content-Length": "0", **(headers or {})})
            resp = conn.getresponse()
            raw = resp.read()
            ctype = resp.getheader("Content-Type", "")
            body = json.loads(raw) if raw and ctype == "application/json" else raw.decode()
            return resp.status, {k.lower(): v for k, v in resp.getheaders()}, body
        finally:
            conn.close()


@pytest.fixture
def make_running():
    """Factory: a server around a service on a fake clock; yields (client, service, clock)."""
    servers = []

    def start(**cfg):
        clock = FakeClock(1_000)
        service = HotKeyService(clock, Config(**cfg))
        server = make_server(service)
        serve_in_background(server)
        servers.append(server)
        client = Client(server.server_address[1])
        client.handler = server.RequestHandlerClass  # for the tests that shorten its timeout
        return client, service, clock

    yield start
    for server in servers:
        server.shutdown()
        server.server_close()


@pytest.fixture
def running(make_running):
    """The default service (every mitigation on, rate limit 10/s per client and key)."""
    return make_running(rate_limit_per_s=10.0, rate_limit_burst=3.0)
