"""Shared fixtures for the integration tests: a real server on a free localhost port.

Author: Animesh Kumar Dubey
"""

import http.client
import json

import pytest

from amqp_broker import Broker, FakeClock
from amqp_broker.examples import build_routing_topology
from amqp_broker.http_api import make_server, serve_in_background


class Client:
    """A tiny HTTP client that returns (status, headers, parsed JSON or raw text)."""

    def __init__(self, port: int, api=None) -> None:
        self.port = port
        self.api = api  # the server's Api object, for what a client cannot see (its channels)

    def call(self, method, path, body=None, channel="test", raw=None, headers=None):
        conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=10)
        h = {"Content-Type": "application/json", **(headers or {})}
        if channel:
            h["X-Channel"] = channel
        data = raw if raw is not None else (json.dumps(body).encode() if body is not None else None)
        try:
            conn.request(method, path, body=data, headers=h)
            resp = conn.getresponse()
            payload = resp.read()
            hdrs = {k.lower(): v for k, v in resp.getheaders()}
            if hdrs.get("content-type", "").startswith("application/json"):
                return resp.status, hdrs, json.loads(payload)
            return resp.status, hdrs, payload.decode()
        finally:
            conn.close()


@pytest.fixture
def running():
    """A server around a broker on a fake clock with example 1's topology; yields (client, broker, clock)."""
    clock = FakeClock(0)
    broker = Broker(clock, fsync_interval_ms=0, memory_high_watermark_bytes=10_000)
    build_routing_topology(broker)
    server = make_server(broker)
    serve_in_background(server)
    yield Client(server.server_address[1], server.api), broker, clock
    server.shutdown()
    server.server_close()
