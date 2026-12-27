"""Shared fixtures for the integration tests: a real server on a free localhost port.

Author: Animesh Kumar Dubey
"""

import http.client
import json
import socket

import pytest

from stores.clock import FakeClock
from stores.http_api import make_server, serve_in_background
from stores.service import Config, StoresService

T0 = 1_700_000_400_000  # block aligned is not needed; any fixed time keeps the tests reproducible


class Client:
    """A tiny HTTP client that returns (status, headers, decoded body)."""

    def __init__(self, port: int) -> None:
        self.port = port

    def call(self, method, path, body=None, headers=None):
        conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=10)
        try:
            raw = b"" if body is None else (body if isinstance(body, bytes) else json.dumps(body).encode())
            conn.request(method, path, body=raw, headers={"Content-Length": str(len(raw)), **(headers or {})})
            resp = conn.getresponse()
            data = resp.read()
            ctype = resp.getheader("Content-Type", "")
            out = json.loads(data) if ctype == "application/json" else data.decode()
            return resp.status, {k.lower(): v for k, v in resp.getheaders()}, out
        finally:
            conn.close()

    def head(self, path):
        """HEAD has no body to decode: (status, headers)."""
        conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=10)
        try:
            conn.request("HEAD", path)
            resp = conn.getresponse()
            assert resp.read() == b""
            return resp.status, {k.lower(): v for k, v in resp.getheaders()}
        finally:
            conn.close()

    def raw(self, *parts, half_close=False):
        """Send bytes as they are and return everything the server sends until it closes the connection."""
        with socket.create_connection(("127.0.0.1", self.port), timeout=10) as sock:
            for part in parts:
                sock.sendall(part)
            if half_close:
                sock.shutdown(socket.SHUT_WR)
            out = b""
            while chunk := sock.recv(65536):
                out += chunk
            return out


@pytest.fixture
def make_running():
    """Factory: a server around a service on a fake clock; yields (client, service, clock)."""
    servers = []

    def start(**cfg):
        clock = FakeClock(T0)
        service = StoresService(clock, Config(**cfg))
        server = make_server(service)
        serve_in_background(server)
        servers.append(server)
        return Client(server.server_address[1]), service, clock

    yield start
    for server in servers:
        server.shutdown()
        server.server_close()


@pytest.fixture
def running(make_running):
    """The default service (4 TSDB shards, 4 search shards with 1 replica, refresh every second)."""
    return make_running()
