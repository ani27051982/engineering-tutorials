"""Integration: /metrics, request ids and structured logs.

Author: Animesh Kumar Dubey
"""

import json
import logging

import pytest

from hotkeys.metrics import parse_prometheus_text

pytestmark = pytest.mark.integration


def test_metrics_count_requests_sources_hot_keys_and_shed_reads(make_running):
    client, service, clock = make_running(splitting=False)
    client.call("GET", "/items/a")
    client.call("GET", "/items/a")
    client.call("PUT", "/items/a")
    client.call("POST", "/like/a")
    for _ in range(600):
        clock.advance(0.25)
        service.get_item("celebrity")
    status, headers, text = client.call("GET", "/metrics")
    assert status == 200 and headers["content-type"].startswith("text/plain; version=0.0.4")
    assert "# TYPE http_request_duration_seconds histogram" in text
    assert "# TYPE cache_read_model_latency_seconds histogram" in text
    m = parse_prometheus_text(text)
    assert m['http_requests_total{method="GET",route="/items/{key}",status="200"}'] == 2
    assert m['http_requests_total{method="PUT",route="/items/{key}",status="200"}'] == 1
    assert m['http_requests_total{method="POST",route="/like/{key}",status="200"}'] == 1
    assert m["hotkey_hot_keys"] == 1 and m['hotkey_events_total{event="detected"}'] == 1
    assert m['cache_reads_total{source="near_cache"}'] == service.stats["near_hits"] > 0
    assert m['hotkey_events_total{event="likes"}'] == 1
    assert sum(v for k, v in m.items() if k.startswith("cache_reads_total")) == service.stats["reads"]
    assert m[f'cache_shard_operations_total{{node="{service.owner("celebrity")}"}}'] > 0
    assert m["hotkey_detector_memory_bytes"] > 0


def test_metric_labels_use_route_templates_not_keys(running):
    client, _, _ = running
    client.call("GET", "/items/secret-user-42")
    text = client.call("GET", "/metrics")[2]
    assert 'route="/items/{key}"' in text and "secret-user-42" not in text


def test_request_id_is_echoed_or_generated_and_logged(running, caplog):
    client, _, clock = running
    with caplog.at_level(logging.INFO, logger="hotkeys"):
        _, h1, _ = client.call("GET", "/items/k1", {"X-Request-ID": "demo-1"})
        clock.advance(10)  # past the first fetch, so the second read is not coalesced with it
        _, h2, _ = client.call("GET", "/items/k1", {"X-Request-ID": "bad id!", "X-Client-Id": "bot"})
    assert h1["x-request-id"] == "demo-1" and h2["x-request-id"].startswith("req-")
    lines = [json.loads(r.getMessage()) for r in caplog.records if r.name == "hotkeys.http"]
    assert lines[0]["request_id"] == "demo-1" and lines[0]["key"] == "k1" and lines[0]["source"] == "origin"
    assert lines[0]["client"] is None and lines[1]["client"] == "bot"
    assert lines[1]["source"] == "shard" and {line["route"] for line in lines} == {"/items/{key}"}
