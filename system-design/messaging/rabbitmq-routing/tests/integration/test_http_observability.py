"""Integration: /metrics (depth, unacked, rates, confirms, HTTP), request ids and structured logs.

Author: Animesh Kumar Dubey
"""

import json
import logging

import pytest

from amqp_broker.metrics import parse_prometheus_text

pytestmark = pytest.mark.integration


def test_metrics_show_depth_unacked_rates_and_outcomes(running):
    client, _, clock = running
    for i in range(4):
        client.call("POST", "/exchanges/events/publish",
                    {"routing_key": "orders.eu.created", "body": f"o{i}", "properties": {"delivery_mode": 2}})
    client.call("POST", "/exchanges/events/publish", {"routing_key": "users.signup", "body": "u"})
    got = client.call("POST", "/queues/eu-orders/get", {"count": 3})[2]["messages"]
    client.call("POST", "/ack", {"delivery_tag": got[0]["delivery_tag"]})
    clock.advance(1_000)  # rates average over the last 10 completed seconds
    status, headers, text = client.call("GET", "/metrics", channel=None)
    assert status == 200 and headers["content-type"].startswith("text/plain; version=0.0.4")
    assert "# TYPE amqp_queue_messages_ready gauge" in text
    assert "# TYPE amqp_confirm_latency_seconds histogram" in text
    m = parse_prometheus_text(text)
    assert m['amqp_queue_messages_ready{queue="eu-orders"}'] == 1
    assert m['amqp_queue_messages_unacked{queue="eu-orders"}'] == 2
    assert m['amqp_queue_messages_ready{queue="all-orders"}'] == 4
    assert m['amqp_queue_messages_ready{queue="unrouted"}'] == 1
    assert m['amqp_messages_published_total{exchange="events"}'] == 5
    assert m["amqp_messages_alternate_total"] == 1
    assert m['amqp_messages_acked_total{queue="eu-orders"}'] == 1
    assert m['amqp_confirms_total{result="ack"}'] == 5
    assert m["amqp_publish_rate_per_second"] == 0.5 and m["amqp_deliver_rate_per_second"] == 0.3
    assert m['http_requests_total{method="POST",route="/exchanges/{name}/publish",status="200"}'] == 5
    assert m['http_requests_total{method="POST",route="/queues/{name}/get",status="200"}'] == 1


def test_metric_labels_use_route_templates_not_names(running):
    client, _, _ = running
    client.call("GET", "/queues/does-not-exist")
    text = client.call("GET", "/metrics", channel=None)[2]
    assert 'route="/queues/{name}",status="404"' in text and "does-not-exist" not in text


def test_request_id_is_echoed_or_generated_and_logged(running, caplog):
    client, _, _ = running
    with caplog.at_level(logging.INFO, logger="amqp_broker"):
        _, h1, _ = client.call("GET", "/health", headers={"X-Request-ID": "demo-1"})
        _, h2, _ = client.call("GET", "/health", headers={"X-Request-ID": "bad id!"})
    assert h1["x-request-id"] == "demo-1" and h2["x-request-id"].startswith("req-")
    lines = [json.loads(r.getMessage()) for r in caplog.records if r.name == "amqp_broker.http"]
    assert lines[0]["request_id"] == "demo-1" and lines[0]["route"] == "/health" and lines[0]["status"] == 200
    assert lines[1]["request_id"] == h2["x-request-id"]
    assert all({"duration_ms", "channel", "method", "path"} <= set(line) for line in lines)


def test_returned_message_is_logged_with_its_correlation_id(running, caplog):
    client, _, _ = running
    with caplog.at_level(logging.INFO, logger="amqp_broker"):
        client.call("POST", "/exchanges/payments/publish",
                    {"routing_key": "cash", "body": "x", "mandatory": True,
                     "properties": {"correlation_id": "pay-7"}})
    lines = [json.loads(r.getMessage()) for r in caplog.records if r.name == "amqp_broker"]
    returned = [x for x in lines if x["event"] == "returned"]
    assert returned == [{"event": "returned", "request_id": "pay-7", "broker": "rabbit@node1",
                         "exchange": "payments", "routing_key": "cash"}]
