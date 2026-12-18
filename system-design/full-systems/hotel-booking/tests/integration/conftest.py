"""Shared fixtures for the integration tests: the live service and HTTP API on a free localhost port.

Author: Animesh Kumar Dubey
"""

import http.client
import json

import pytest

from hotel.http_api import make_server, serve_in_background
from hotel.live import LiveConfig, LiveService


class Client:
    """A tiny HTTP client that returns (status, headers, parsed JSON or raw text)."""

    def __init__(self, port: int) -> None:
        self.port = port

    def call(self, method, path, body=None, raw=None, headers=None):
        conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=30)
        h = {"Content-Type": "application/json", **(headers or {})}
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


def fast_config(**kw) -> LiveConfig:
    """Live defaults with a short event lag, so the search cache catches up within a test."""
    return LiveConfig(**{"event_lag_s": 0.05, "tick_s": 0.02, **kw})


@pytest.fixture
def running():
    """The live service behind a real server on port 0; yields (client, live)."""
    live = LiveService(fast_config()).start()
    server = make_server(live)
    serve_in_background(server)
    yield Client(server.server_address[1]), live
    server.shutdown()
    server.server_close()
    live.stop()


def booking(guest="ana", hotel="lis-001", ci="2027-05-01", co="2027-05-03", mode="pay_now", card="tok_visa",
            rooms=1):
    return {"guest_id": guest, "hotel_id": hotel, "room_type": "std", "check_in": ci, "check_out": co,
            "rooms": rooms, "payment": {"mode": mode, "card": card}}
