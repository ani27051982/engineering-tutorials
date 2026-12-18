"""Shared fixtures for the integration tests: the real service and HTTP API on a free localhost port.

Author: Animesh Kumar Dubey
"""

import http.client
import json

import pytest

from autoscaler.controller import ControllerConfig
from autoscaler.fleet import FleetConfig
from autoscaler.http_api import make_server, serve_in_background
from autoscaler.live import LiveConfig, LiveService


def fast_config(**kw) -> LiveConfig:
    """The live defaults with every delay shortened, so a test scales up and down in about a second."""
    fleet = FleetConfig(min_size=1, max_size=6, boot_s=0.3, app_start_s=0.1, probe_period_s=0.1, warmup_s=0.3,
                        slots=4, cores=1.0, drain_timeout_s=3.0, launch_timeout_s=1.5, cache_warm_requests=5,
                        breaker_window_s=10.0, breaker_backoff_s=5.0)
    ctl = ControllerConfig(interval_s=0.25, down_window_s=1.5, max_metric_age_s=1.5, max_up=(4, 1.0))
    return LiveConfig(**{"fleet": fleet, "controller": ctl, "scrape_s": 0.25, "window_s": 0.5, "tick_s": 0.05, **kw})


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


@pytest.fixture
def running():
    """The service with short delays behind a real server on port 0; yields (client, service)."""
    service = LiveService(fast_config()).start()
    server = make_server(service)
    serve_in_background(server)
    yield Client(server.server_address[1]), service
    server.shutdown()
    server.server_close()
    service.stop()
