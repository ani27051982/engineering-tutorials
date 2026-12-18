"""Integration: /metrics, JSON logs with request ids, and that the numbers agree with what clients saw.

Author: Animesh Kumar Dubey
"""

import json
import logging
import time

import pytest

from autoscaler.metrics import parse_prometheus_text

pytestmark = pytest.mark.integration


def test_metrics_is_prometheus_text_with_the_autoscaler_series(running):
    client, _ = running
    client.call("POST", "/work", {"io_ms": 1})
    status, headers, text = client.call("GET", "/metrics")
    assert status == 200 and headers["content-type"].startswith("text/plain; version=0.0.4")
    m = parse_prometheus_text(text)
    for name in ("autoscaler_desired_instances", "autoscaler_min_instances", "autoscaler_max_instances",
                 "autoscaler_launch_breaker_open", "autoscaler_killed_requests_total", 'autoscaler_instances{state="ready"}', "autoscaler_queue_depth",
                 "autoscaler_in_flight", "autoscaler_metric_age_seconds", "autoscaler_instance_seconds_total",
                 "autoscaler_failed_launches_total", 'work_requests_total{result="ok"}', "work_latency_seconds_count",
                 'http_requests_total{method="POST",route="/work",status="200"}'):
        assert name in m, name
    assert m['work_requests_total{result="ok"}'] == 1 and m['autoscaler_instances{state="ready"}'] == 1


def test_every_request_logs_one_json_line_with_its_request_id(running, caplog):
    client, _ = running
    with caplog.at_level(logging.INFO, logger="autoscaler"):
        client.call("POST", "/work", {"io_ms": 1}, headers={"X-Request-ID": "trace-42"})
    lines = [json.loads(r.getMessage()) for r in caplog.records if r.name == "autoscaler.http"]
    mine = [x for x in lines if x.get("request_id") == "trace-42"]
    assert len(mine) == 1 and mine[0]["event"] == "http_request" and mine[0]["status"] == 200


def test_scale_decisions_log_with_a_controller_request_id(running, caplog):
    client, _ = running

    def decisions():
        return [x for x in (json.loads(r.getMessage()) for r in caplog.records if r.name == "autoscaler.live")
                if x["event"] == "decision"]

    with caplog.at_level(logging.INFO, logger="autoscaler"):
        client.call("POST", "/load", {"requests": 200, "concurrency": 12, "io_ms": 30})
        deadline = time.monotonic() + 10
        while time.monotonic() < deadline and not decisions():
            time.sleep(0.05)
    first = decisions()[0]
    assert first["request_id"].startswith("ctl-") and first["action"] == "scale_up" and "ceil(" in first["reason"]
