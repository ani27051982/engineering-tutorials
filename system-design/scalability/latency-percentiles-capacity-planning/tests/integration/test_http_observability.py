"""Integration: /metrics, request ids and structured JSON logs.

Author: Animesh Kumar Dubey
"""

import json
import logging

import pytest

from latency.metrics import parse_prometheus_text

pytestmark = pytest.mark.integration


def test_metrics_expose_request_counts_sample_counters_and_series_buckets(running):
    client, _, _ = running
    batch = {"series": "checkout", "host": "web-1", "latencies_ms": [1.0, 2.0, 300.0], "batch_id": "b"}
    client.call("POST", "/samples", batch)
    client.call("POST", "/samples", batch)
    client.call("GET", "/percentiles?series=checkout")
    status, headers, text = client.call("GET", "/metrics")
    assert status == 200 and headers["content-type"].startswith("text/plain; version=0.0.4")
    assert "# TYPE http_request_duration_seconds histogram" in text
    assert "# TYPE ingested_latency_seconds histogram" in text
    m = parse_prometheus_text(text)
    assert m['http_requests_total{method="POST",route="/samples",status="200"}'] == 2
    assert m['http_requests_total{method="GET",route="/percentiles",status="200"}'] == 1
    assert m['latency_samples_total{result="accepted"}'] == 3
    assert m['latency_samples_total{result="duplicate"}'] == 3
    assert m['latency_batches_total{result="duplicate"}'] == 1
    assert m['ingested_latency_seconds_bucket{series="checkout",le="0.005"}'] == 2
    assert m['ingested_latency_seconds_bucket{series="checkout",le="+Inf"}'] == 3
    assert m['ingested_latency_seconds_count{series="checkout"}'] == 3
    # buckets are cumulative: never decreasing in le order
    buckets = [v for k, v in m.items() if k.startswith('ingested_latency_seconds_bucket{series="checkout"')]
    assert buckets == sorted(buckets)


def test_unknown_paths_do_not_create_label_values(running):
    client, _, _ = running
    client.call("GET", "/secret-user-42")
    text = client.call("GET", "/metrics")[2]
    assert 'route="unknown"' in text and "secret-user-42" not in text


def test_request_id_is_echoed_or_generated_and_logged(running, caplog):
    client, _, _ = running
    with caplog.at_level(logging.INFO, logger="latency"):
        _, headers, _ = client.call("POST", "/samples", {"series": "s", "host": "h", "latencies_ms": [1.0]},
                                    headers={"X-Request-ID": "trace-42"})
        _, generated, _ = client.call("GET", "/health", headers={"X-Request-ID": "bad id with spaces"})
    assert headers["x-request-id"] == "trace-42"
    assert generated["x-request-id"].startswith("req-")
    lines = [json.loads(r.getMessage()) for r in caplog.records]
    http_lines = [r for r in lines if r["event"] == "http_request"]
    first = next(r for r in http_lines if r["request_id"] == "trace-42")
    assert first["route"] == "/samples" and first["status"] == 200 and first["accepted"] == 1
    assert any(r["request_id"] == generated["x-request-id"] for r in http_lines)
    assert all(list(r)[:2] == ["event", "request_id"] for r in lines)
