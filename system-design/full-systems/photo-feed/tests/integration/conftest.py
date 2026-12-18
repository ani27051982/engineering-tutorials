"""Shared fixtures for the integration tests: a real server on a free localhost port.

Author: Animesh Kumar Dubey
"""

import http.client
import json

import pytest

from photofeed import Config, FakeClock, PhotoService
from photofeed.client import parse_signed, sample_photo
from photofeed.http_api import make_server, serve_in_background
from photofeed.simulation import T0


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
            decoded = json.loads(payload) if ctype == "application/json" else payload
            return resp.status, {k.lower(): v for k, v in resp.getheaders()}, decoded
        finally:
            conn.close()

    # -- shortcuts for the common flow ---------------------------------------------------
    def user(self, name, private=False):
        st, _, body = self.call("POST", "/users", {"username": name, "private": private})
        assert st == 201, body
        return body["user_id"]

    def follow(self, follower, followee):
        st, _, body = self.call("POST", "/follows", {"follower_id": follower, "followee_id": followee})
        assert st == 200, body
        return body["status"]

    def post(self, user, seed, key=None, caption=""):
        photo = sample_photo(seed)
        st, _, up = self.call("POST", "/uploads", {"user_id": user, "size_bytes": len(photo)})
        assert st == 201, up
        st, _, out = self.call("PUT", up["url"], raw=photo, headers={"Content-Type": "application/octet-stream"})
        assert st == 200, out
        st, _, view = self.call("POST", "/posts", {"user_id": user, "upload_id": up["upload_id"], "caption": caption},
                                headers={"Idempotency-Key": key or f"k-{seed}"})
        assert st == 202, view
        return view["post_id"]

    def process(self):
        st, _, body = self.call("POST", "/admin/process")
        assert st == 200
        return body

    def feed(self, viewer, limit=50):
        ids, cursor = [], None
        while True:
            path = f"/feed?viewer_id={viewer}&limit={limit}" + (f"&cursor={cursor}" if cursor else "")
            st, _, page = self.call("GET", path)
            assert st == 200, page
            ids += [p["post_id"] for p in page["posts"]]
            cursor = page["next_cursor"]
            if not cursor:
                return ids


def signed(url):
    """Split a signed URL into (path, expires, sig)."""
    path, q = parse_signed(url)
    return path, q.get("expires"), q.get("sig")


@pytest.fixture
def make_running():
    """Factory: a server around a service on a fake clock; returns (client, service, clock)."""
    servers = []

    def start(**cfg):
        clock = FakeClock(T0)
        service = PhotoService(clock, Config(**cfg))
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
    """The default service (celebrity threshold 1,000, 256 logical shards)."""
    return make_running()
