"""Shared fixtures for the integration tests: real servers on free localhost ports.

Author: Animesh Kumar Dubey
"""

import http.client
import json

import pytest

from cachecheck import FakeClock, Fleet
from cachecheck.http_api import HttpSystem, make_server, serve_in_background
from cachecheck.service import Service


class Client:
    """A tiny HTTP client that returns (status, headers, decoded body)."""

    def __init__(self, port):
        self.port = port

    def call(self, method, path, body=None, headers=None):
        connection = http.client.HTTPConnection("127.0.0.1", self.port, timeout=10)
        try:
            connection.request(method, path, body=body, headers=headers or {})
            response = connection.getresponse()
            raw = response.read()
            kind = response.getheader("Content-Type")
            return (response.status, {k.lower(): v for k, v in response.getheaders()},
                    json.loads(raw) if raw and kind == "application/json" else raw.decode())
        finally:
            connection.close()

    def put(self, key, value):
        return self.call("PUT", f"/items/{key}", json.dumps({"value": value}))[2]


class Watched:
    """The fleet behind one server, the checker in another service that reaches it over HTTP only."""

    def __init__(self, open_server):
        self.clock = FakeClock(0)
        self.fleet = Fleet(self.clock, lag_ms=50, fill_ms=(5, 50), slow_fill_ms=(200, 300), lost_one_in=1)
        self._open = open_server
        self.system = self._open(self.system_service())
        self.monitor = Service(Fleet(self.clock), self.clock)  # its own fleet is never used
        self.monitor.watch(HttpSystem(self.system.port, timeout_s=5))
        self.api = self._open(self.monitor)

    def system_service(self):
        """What the first server serves; called again when a test restarts it."""
        return Service(self.fleet, self.clock)

    def run(self, ms):
        """Move time in steps of 100 ms: the fleet beats, the checker ticks."""
        for _ in range(ms // 100):
            self.clock.advance(100)
            if self.clock.now_ms() % 1_000 == 0:
                self.fleet.heartbeat()
            self.monitor.checker.tick()

    def report(self):
        """The checker's report, as its users get it."""
        return self.api.call("GET", "/report")[2]


@pytest.fixture
def open_server():
    """Factory: serve a service on a port (0 = any free one); the client can ``close`` it early."""
    servers = []

    def start(service, port=0):
        server = make_server(service, port)
        serve_in_background(server)
        client = Client(server.server_address[1])

        def close():
            server.shutdown()
            server.server_close()
            servers.remove(server)

        client.close, client.server = close, server
        servers.append(server)
        return client

    yield start
    for server in servers:
        server.shutdown()
        server.server_close()


@pytest.fixture
def watched(open_server):
    """A healthy fleet and its checker, two servers, one fake clock."""
    return Watched(open_server)
