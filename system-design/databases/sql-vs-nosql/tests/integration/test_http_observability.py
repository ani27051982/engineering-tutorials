"""Integration: /metrics, request ids and structured logs.

Author: Animesh Kumar Dubey
"""

import json
import logging

import pytest

from sqlnosql.metrics import parse_prometheus_text

pytestmark = pytest.mark.integration


def test_metrics_count_requests_and_database_work_per_model(running):
    client, service, _ = running
    client.call("GET", "/users/u0054/orders?model=wide")
    client.call("GET", "/users/u0054/orders?model=graph")
    client.call("GET", "/reports/revenue?model=all")
    client.call("POST", "/orders?model=document", {"user_id": "u0054", "items": [{"product_id": "p0058", "qty": 1}]},
                {"Idempotency-Key": "k1"})
    client.call("POST", "/orders?model=document", {"user_id": "u0054", "items": [{"product_id": "p0058", "qty": 1}]},
                {"Idempotency-Key": "k1"})
    client.call("POST", "/orders?model=wide", {"user_id": "u0054", "items": [{"product_id": "p0039", "qty": 99}]})
    status, headers, text = client.call("GET", "/metrics")
    assert status == 200 and headers["content-type"].startswith("text/plain; version=0.0.4")
    assert "# TYPE http_request_duration_seconds histogram" in text
    assert "# TYPE db_wide_model_latency_seconds histogram" in text
    m = parse_prometheus_text(text)
    assert m['http_requests_total{method="GET",route="/users/{user}/orders",status="200",model="wide"}'] == 1
    assert m['http_requests_total{method="GET",route="/reports/revenue",status="200",model="all"}'] == 1
    assert m['http_requests_total{method="POST",route="/orders",status="201",model="document"}'] == 1
    assert m['http_requests_total{method="POST",route="/orders",status="200",model="document"}'] == 1
    assert m['http_requests_total{method="POST",route="/orders",status="409",model="wide"}'] == 1
    assert m['db_operations_total{model="document",op="place_order",outcome="ok"}'] == 1
    assert m['db_operations_total{model="document",op="place_order",outcome="duplicate"}'] == 1
    assert m['db_operations_total{model="wide",op="place_order",outcome="out_of_stock"}'] == 1
    for model in ("sql", "document", "wide", "graph"):  # model=all ran the report on every model
        assert m[f'db_operations_total{{model="{model}",op="revenue_report",outcome="ok"}}'] == 1
    assert m['db_scatter_operations_total{model="sql"}'] == 1  # the report has no partition key in SQL
    assert m['db_two_phase_writes_total{model="document"}'] == 1
    assert m['db_items_read_total{model="graph"}'] > m['db_items_read_total{model="wide"}']
    assert m['shop_orders{model="document"}'] == 1501 and m['shop_orders{model="sql"}'] == 1500
    assert m["document_largest_bytes"] > 0


def test_metric_labels_use_route_templates_not_ids(running):
    client, _, _ = running
    client.call("GET", "/users/u0123/orders")
    client.call("GET", "/products/p0077?model=wide")
    text = client.call("GET", "/metrics")[2]
    assert 'route="/users/{user}/orders"' in text and "u0123" not in text and "p0077" not in text


def test_request_id_is_echoed_or_generated_and_logged(running, caplog):
    client, _, _ = running
    with caplog.at_level(logging.INFO, logger="sqlnosql"):
        _, h1, _ = client.call("GET", "/products/p0001?model=document", headers={"X-Request-ID": "demo-1"})
        _, h2, _ = client.call("GET", "/products/p0001?model=graph", headers={"X-Request-ID": "bad id!"})
    assert h1["x-request-id"] == "demo-1" and h2["x-request-id"].startswith("req-")
    lines = [json.loads(r.getMessage()) for r in caplog.records if r.name == "sqlnosql.http"]
    assert lines[0]["event"] == "http_request" and lines[0]["request_id"] == "demo-1"
    assert lines[0]["model"] == "document" and lines[0]["status"] == 200
    assert lines[1]["request_id"] == h2["x-request-id"] and lines[1]["route"] == "/products/{product}"
