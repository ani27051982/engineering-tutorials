"""Integration: the HTTP API over a real socket (routing, get/ack/nack, declare, errors).

Author: Animesh Kumar Dubey
"""

import pytest

pytestmark = pytest.mark.integration


def test_health_and_overview(running):
    client, _, _ = running
    assert client.call("GET", "/health")[2] == {"status": "ok"}
    names = {q["name"] for q in client.call("GET", "/overview")[2]["queues"]}
    assert {"eu-orders", "all-orders", "failures", "unrouted", "audit", "pdf-eu"} <= names


def test_topic_publish_routes_confirms_and_falls_back_to_the_alternate_exchange(running):
    client, _, _ = running
    status, _, body = client.call("POST", "/exchanges/events/publish",
                                  {"routing_key": "orders.eu.payment.failed", "body": "x",
                                   "properties": {"delivery_mode": 2}})
    assert status == 200 and body["routed"] == ["all-orders", "failures"] and body["confirm"] == "ack"
    body = client.call("POST", "/exchanges/events/publish", {"routing_key": "users.signup", "body": "y"})[2]
    assert body["routed"] == ["unrouted"] and body["via_alternate"] is True


def test_mandatory_unroutable_publish_is_returned(running):
    client, _, _ = running
    body = client.call("POST", "/exchanges/payments/publish",
                       {"routing_key": "cash", "body": "z", "mandatory": True})[2]
    assert body["routed"] == [] and body["returned"] is True


def test_headers_exchange_over_http(running):
    client, _, _ = running
    body = client.call("POST", "/exchanges/documents/publish",
                       {"routing_key": "", "body": "doc",
                        "properties": {"headers": {"format": "pdf", "region": "eu", "sla": "gold"}}})[2]
    assert body["routed"] == ["pdf-eu", "urgent"]


def test_get_ack_nack_and_redelivered_flag(running):
    client, broker, _ = running
    for i in range(3):
        client.call("POST", "/exchanges/amq.default/publish", {"routing_key": "audit", "body": f"m{i}"})
    got = client.call("POST", "/queues/audit/get", {"count": 2})[2]["messages"]
    assert [m["body"] for m in got] == ["m0", "m1"] and [m["delivery_tag"] for m in got] == [1, 2]
    assert client.call("GET", "/queues/audit")[2]["unacked"] == 2
    client.call("POST", "/nack", {"delivery_tag": 1, "requeue": True})
    client.call("POST", "/ack", {"delivery_tag": 2})
    again = client.call("POST", "/queues/audit/get", {"count": 5, "ack_mode": "auto"})[2]["messages"]
    assert [(m["body"], m["redelivered"]) for m in again] == [("m0", True), ("m2", False)]
    assert broker.queue_stats("audit")["unacked"] == 0


def test_reject_without_requeue_dead_letters(running):
    client, _, _ = running
    client.call("PUT", "/exchanges/dlx", {"type": "fanout"})
    client.call("PUT", "/queues/parked", {"durable": True})
    client.call("POST", "/bindings", {"exchange": "dlx", "queue": "parked"})
    client.call("PUT", "/queues/jobs", {"durable": True, "arguments": {"x-dead-letter-exchange": "dlx"}})
    client.call("POST", "/exchanges/amq.default/publish", {"routing_key": "jobs", "body": "bad job"})
    tag = client.call("POST", "/queues/jobs/get", {})[2]["messages"][0]["delivery_tag"]
    assert client.call("POST", "/reject", {"delivery_tag": tag, "requeue": False})[0] == 200
    m = client.call("POST", "/queues/parked/get", {})[2]["messages"][0]
    assert m["body"] == "bad job" and m["properties"]["headers"]["x-death"][0]["reason"] == "rejected"


def test_channels_keep_their_own_delivery_tags(running):
    client, _, _ = running
    for i in range(2):
        client.call("POST", "/exchanges/amq.default/publish", {"routing_key": "audit", "body": f"m{i}"})
    a = client.call("POST", "/queues/audit/get", {}, channel="alice")[2]["messages"][0]
    b = client.call("POST", "/queues/audit/get", {}, channel="bob")[2]["messages"][0]
    assert a["delivery_tag"] == b["delivery_tag"] == 1
    client.call("POST", "/ack", {"delivery_tag": 0, "multiple": True}, channel="alice")
    status, _, err = client.call("POST", "/ack", {"delivery_tag": 1}, channel="alice")
    assert status == 400 and err["error"] == "bad_request"
    assert client.call("POST", "/ack", {"delivery_tag": 1}, channel="bob")[0] == 200


def test_ttl_and_max_length_arguments_over_http(running):
    client, broker, clock = running
    client.call("PUT", "/queues/short", {"arguments": {"x-message-ttl": 100, "x-max-length": 2,
                                                       "x-overflow": "reject-publish"}})
    confirms = [client.call("POST", "/exchanges/amq.default/publish", {"routing_key": "short", "body": str(i)})[2]
                ["confirm"] for i in range(3)]
    assert confirms == ["ack", "ack", "nack"]
    clock.advance(100)
    broker.tick()
    assert client.call("GET", "/queues/short")[2]["ready"] == 0


def test_memory_alarm_answers_503_with_retry_after(running):
    client, _, _ = running
    big = "x" * 4_000
    statuses = [client.call("POST", "/exchanges/amq.default/publish", {"routing_key": "audit", "body": big})[0]
                for _ in range(4)]
    assert statuses[:3] == [200, 200, 200] and statuses[3] == 503
    status, headers, body = client.call("POST", "/exchanges/amq.default/publish",
                                        {"routing_key": "audit", "body": "small"})
    assert status == 503 and headers["retry-after"] == "1" and body["error"] == "blocked"
    client.call("POST", "/queues/audit/get", {"count": 3, "ack_mode": "auto"})
    assert client.call("POST", "/exchanges/amq.default/publish", {"routing_key": "audit", "body": "ok"})[0] == 200


@pytest.mark.parametrize("method,path,body,status", [
    ("POST", "/exchanges/nope/publish", {"routing_key": "k", "body": "x"}, 404),
    ("GET", "/queues/nope", None, 404),
    ("GET", "/nothing/here", None, 404),
    ("PUT", "/exchanges/events", {"type": "direct"}, 409),
    ("PUT", "/exchanges/bad", {"type": "sideways"}, 400),
    ("POST", "/bindings", {"exchange": "events", "queue": "audit", "routing_key": "orders.eu*"}, 400),
    ("POST", "/queues/audit/get", {"count": 0}, 400),
    ("POST", "/queues/audit/get", {"ack_mode": "maybe"}, 400),
    ("POST", "/ack", {"delivery_tag": "one"}, 400),
    ("POST", "/exchanges/events/publish", {"routing_key": "k", "body": "x", "properties": {"colour": 1}}, 400),
    ("PUT", "/queues/q", {"arguments": {"x-overflow": "drop-tail"}}, 400),
    ("PATCH", "/queues/audit", None, 501),
    ("GET", "/exchanges/events/publish", None, 405),
])
def test_errors_map_to_status_codes(running, method, path, body, status):
    client, _, _ = running
    assert client.call(method, path, body)[0] == status


def test_bad_json_and_bad_channel_header(running):
    client, _, _ = running
    assert client.call("POST", "/ack", raw=b"{not json")[0] == 400
    assert client.call("POST", "/ack", raw=b"[1]")[0] == 400
    assert client.call("POST", "/ack", {"delivery_tag": 1}, channel="bad channel!")[0] == 400


def test_delete_queue_returns_its_message_count(running):
    client, _, _ = running
    client.call("POST", "/exchanges/broadcast/publish", {"routing_key": "", "body": "x"})
    status, _, body = client.call("DELETE", "/queues/search-index")
    assert status == 200 and body == {"deleted": "search-index", "messages": 1}
    assert client.call("POST", "/exchanges/broadcast/publish", {"routing_key": "", "body": "y"})[2]["routed"] == [
        "audit", "cache-invalidate"]
