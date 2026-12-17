"""Integration: /metrics (replay and conflict counters), request ids and structured logs.

Author: Animesh Kumar Dubey
"""

import json
import logging

import pytest

from idempotency.metrics import parse_prometheus_text

pytestmark = pytest.mark.integration

BODY = {"from_account": "acc-1", "to": "ext-1", "amount": 700, "currency": "USD"}


def test_metrics_count_replays_conflicts_and_requests(running):
    client, _, _ = running
    client.call("POST", "/transfers", BODY, key="k1")
    client.call("POST", "/transfers", BODY, key="k1")
    client.call("POST", "/transfers", BODY, key="k1")
    client.call("POST", "/transfers", {**BODY, "amount": 1}, key="k1")
    client.call("POST", "/transfers", BODY)
    status, headers, raw = client.call("GET", "/metrics", client=None)
    assert status == 200 and headers["content-type"].startswith("text/plain; version=0.0.4")
    text = raw.decode()
    assert "# TYPE idempotency_replays_total counter" in text
    assert "# TYPE http_request_duration_seconds histogram" in text
    m = parse_prometheus_text(text)
    assert m["idempotency_replays_total"] == 2
    assert m['idempotency_conflicts_total{reason="fingerprint_mismatch"}'] == 1
    assert m["idempotency_keys_created_total"] == 1 and m["idempotency_keys_stored"] == 1
    assert m['idempotency_requests_total{outcome="replay"}'] == 2
    assert m['http_requests_total{method="POST",route="/transfers",status="201"}'] == 3
    assert m['http_requests_total{method="POST",route="/transfers",status="422"}'] == 1
    assert m['http_requests_total{method="POST",route="/transfers",status="400"}'] == 1
    assert m["rail_payouts_total"] == 1 and m['transfers_total{result="succeeded"}'] == 1
    assert m["idempotency_key_store_bytes"] > 300


def test_metric_labels_use_route_templates_not_ids(running):
    client, _, _ = running
    _, _, body = client.call("POST", "/transfers", BODY, key="k1")
    client.call("GET", f"/transfers/{json.loads(body)['id']}")
    text = client.call("GET", "/metrics", client=None)[2].decode()
    assert 'route="/transfers/{id}"' in text and "tr_0000" not in text


def test_request_id_is_echoed_or_generated_and_logged(running, caplog):
    client, _, _ = running
    with caplog.at_level(logging.INFO, logger="idempotency"):
        _, h1, _ = client.call("POST", "/transfers", BODY, key="k1", headers={"X-Request-ID": "demo-1"})
        _, h2, _ = client.call("POST", "/transfers", BODY, key="k1", headers={"X-Request-ID": "bad id!"})
    assert h1["x-request-id"] == "demo-1" and h2["x-request-id"].startswith("req-")
    lines = [json.loads(r.getMessage()) for r in caplog.records if r.name == "idempotency.http"]
    assert lines[0]["request_id"] == "demo-1" and lines[0]["idempotency_key"] == "k1"
    assert lines[0]["replayed"] is False and lines[1]["replayed"] is True
    assert {line["route"] for line in lines} == {"/transfers"}
