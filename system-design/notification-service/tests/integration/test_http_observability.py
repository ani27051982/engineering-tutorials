"""Integration: metrics, request ids, structured logs and delivery receipts over real HTTP.

Author: Animesh Kumar Dubey
"""

import json
import logging
import time
import urllib.error
import urllib.request

import pytest

from notifications import (
    Channel,
    CircuitBreaker,
    FakeClock,
    NotificationService,
    ProviderRouter,
    ProviderState,
    RetryPolicy,
    RoutedProvider,
    ScriptedProvider,
    sample_registry,
)
from notifications.http_api import make_server, serve_in_background
from notifications.metrics import parse_prometheus_text

pytestmark = pytest.mark.integration

DAY0 = 1_767_571_200_000


@pytest.fixture
def running():
    clock = FakeClock(DAY0 + 12 * 3_600_000)
    service = NotificationService(clock, sample_registry(), retry=RetryPolicy(max_attempts=2))
    server = make_server(service)
    serve_in_background(server)
    yield f"http://127.0.0.1:{server.server_address[1]}", service, clock
    server.shutdown()
    server.server_close()


def call(url, method="GET", body=None, headers=None):
    """``(status, headers, parsed body)``; the body is text for non-JSON responses."""
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(url, data=data, method=method,
                                 headers={"Content-Type": "application/json", **(headers or {})})
    try:
        resp = urllib.request.urlopen(req, timeout=10)
    except urllib.error.HTTPError as err:
        resp = err
    with resp:
        raw = resp.read().decode()
        kind = resp.headers.get("Content-Type", "")
        return resp.status, resp.headers, (json.loads(raw) if kind.startswith("application/json") else raw)


def send_code(base, user="ana", key="k1", request_id=None):
    headers = {"Idempotency-Key": key}
    if request_id:
        headers["X-Request-ID"] = request_id
    return call(f"{base}/notifications", "POST", {"user_id": user, "template": "login_code",
                                                    "variables": {"code": "123456"}, "channels": ["sms"],
                                                    "priority": "urgent"}, headers)


def test_metrics_endpoint_counts_requests_sends_and_latency(running):
    base, *_ = running
    call(f"{base}/users/ana", "PUT", {"phone": "+15550100"})
    send_code(base)
    send_code(base)  # a client retry: 200, not a second send
    call(f"{base}/worker/run", "POST")
    status, headers, text = call(f"{base}/metrics")
    assert status == 200 and headers["Content-Type"].startswith("text/plain; version=0.0.4")
    m = parse_prometheus_text(text)
    assert m['http_requests_total{method="POST",route="/notifications",status="202"}'] == 1
    assert m['http_requests_total{method="POST",route="/notifications",status="200"}'] == 1
    assert m['notification_sends_total{channel="sms",priority="urgent"}'] == 1
    assert m['notification_deliveries{status="sent"}'] == 1
    assert m['notification_delivery_latency_seconds_count'] == 1
    assert m["notification_queue_depth"] == 0 and m["notification_dead_letters"] == 0
    assert "# TYPE http_request_duration_seconds histogram" in text
    assert 'http_request_duration_seconds_bucket{le="+Inf"}' in text


def test_request_id_is_echoed_or_generated_and_logged_with_the_notification(running, caplog):
    base, *_ = running
    call(f"{base}/users/bo", "PUT", {"phone": "+15550101"})
    with caplog.at_level(logging.INFO, logger="notifications.http"):
        status, headers, body = send_code(base, "bo", "kb", request_id="support-ticket-42")
        _, generated, _ = call(f"{base}/stats")
        # The access log line is written after the response is sent, by the server's
        # handler thread, so on a slow machine it can arrive a moment after the client
        # already has its answer: wait for it (briefly) instead of racing it.
        deadline = time.monotonic() + 5
        while time.monotonic() < deadline and not any(
            '"support-ticket-42"' in r.getMessage() for r in caplog.records if r.name == "notifications.http"
        ):
            time.sleep(0.01)
    assert status == 202 and headers["X-Request-ID"] == "support-ticket-42"
    assert generated["X-Request-ID"].startswith("req-")
    lines = [json.loads(r.getMessage()) for r in caplog.records if r.name == "notifications.http"]
    post = next(line for line in lines if line["request_id"] == "support-ticket-42")
    assert post["event"] == "http_request" and post["route"] == "/notifications" and post["status"] == 202
    assert post["notification_id"] == body["notification_id"] and post["duplicate"] is False
    assert list(post)[:2] == ["event", "request_id"]


def test_errors_carry_the_request_id(running):
    base, *_ = running
    status, headers, body = call(f"{base}/notifications/n999", headers={"X-Request-ID": "trace-1"})
    assert status == 404 and body["request_id"] == "trace-1" == headers["X-Request-ID"]
    status, _, body = call(f"{base}/receipts", "POST", {"provider": "sms"})
    assert status == 400 and "provider_message_id" in body["error"]


def test_receipts_are_idempotent_and_order_independent_over_http(running):
    base, service, _ = running
    call(f"{base}/users/cy", "PUT", {"phone": "+15550102"})
    _, _, n = send_code(base, "cy", "kc")
    call(f"{base}/worker/run", "POST")
    nid = n["notification_id"]
    msg_id = service.receipts.get(f"{nid}:sms").provider_message_id
    post = lambda status, at, cb: call(f"{base}/receipts", "POST", {  # noqa: E731
        "provider": "sms", "provider_message_id": msg_id, "status": status, "event_at": at, "callback_id": cb})
    assert post("delivered", DAY0 + 50_000_000, "cb-2")[2] == {"result": "applied"}
    assert post("delivered", DAY0 + 50_000_000, "cb-2")[2] == {"result": "duplicate"}  # webhook retried
    assert post("sent", DAY0 + 49_000_000, "cb-1")[2] == {"result": "stale"}  # arrived late
    _, _, receipts = call(f"{base}/notifications/{nid}/receipts")
    assert receipts["receipts"]["sms"]["status"] == "delivered"
    assert call(f"{base}/receipts", "POST", {"provider": "sms", "provider_message_id": "unknown",
                                             "status": "delivered"})[2] == {"result": "parked"}
    m = parse_prometheus_text(call(f"{base}/metrics")[2])
    assert m['receipt_callbacks_total{result="applied"}'] == 1
    assert m['receipt_callbacks_total{result="duplicate"}'] == 1
    assert m['receipt_callbacks_total{result="parked"}'] == 1


def test_service_with_two_sms_providers_fails_over_and_shows_breaker_state():
    clock = FakeClock(DAY0 + 12 * 3_600_000)
    a, b = ScriptedProvider(Channel.SMS, clock, "sms-a"), ScriptedProvider(Channel.SMS, clock, "sms-b")
    router = ProviderRouter([ProviderState("sms-a", weight=100, breaker=CircuitBreaker(window=10, min_calls=5)),
                             ProviderState("sms-b", weight=1, breaker=CircuitBreaker())])
    routed = RoutedProvider(Channel.SMS, [a, b], router, clock)
    service = NotificationService(clock, sample_registry(), providers={Channel.SMS: routed},
                                  retry=RetryPolicy(max_attempts=2))
    server = make_server(service)
    serve_in_background(server)
    base = f"http://127.0.0.1:{server.server_address[1]}"
    try:
        a.always_fail = True
        for i in range(12):
            call(f"{base}/users/u{i}", "PUT", {"phone": f"+1555020{i:02d}"})
            send_code(base, f"u{i}", f"k{i}")
        call(f"{base}/worker/run", "POST")
        _, _, stats = call(f"{base}/stats")
        assert len(b.sent) == 12 and len(a.sent) == 0  # every code still went out, through sms-b
        assert a.attempts == 5  # then the breaker opened and sms-a was not called again
        assert stats["provider_sends"]["sms"] == 12
        m = parse_prometheus_text(call(f"{base}/metrics")[2])
        assert m['provider_breaker_state{provider="sms-a"}'] == 2  # open
        assert m['provider_breaker_state{provider="sms-b"}'] == 0
    finally:
        server.shutdown()
        server.server_close()
