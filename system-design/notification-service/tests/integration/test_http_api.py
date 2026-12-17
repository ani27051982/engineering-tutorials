"""Integration: the notification service behind a real HTTP server on localhost.

Author: Animesh Kumar Dubey
"""

import json
import urllib.error
import urllib.request

import pytest

from notifications import Channel, FakeClock, NotificationService, RetryPolicy, sample_registry
from notifications.http_api import make_server, serve_in_background

pytestmark = pytest.mark.integration

DAY0 = 1_767_571_200_000
ORDER = {"name": "Ana", "order_id": 42, "eta": "Friday"}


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
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(url, data=data, method=method,
                                 headers={"Content-Type": "application/json", **(headers or {})})
    try:
        with urllib.request.urlopen(req, timeout=10) as resp:
            return resp.status, json.loads(resp.read())
    except urllib.error.HTTPError as err:
        return err.code, json.loads(err.read())


def test_profile_send_deliver_and_read_status(running):
    base, service, _ = running
    status, profile = call(f"{base}/users/ana", "PUT", {"email": "ana@example.com", "phone": "+15550100"})
    assert status == 200 and profile["phone"] == "+15550100"
    body = {"user_id": "ana", "template": "order_shipped", "variables": ORDER}
    status, n = call(f"{base}/notifications", "POST", body, {"Idempotency-Key": "order-42"})
    assert status == 202 and n["deliveries"]["push"]["status"] == "no_address"
    status, again = call(f"{base}/notifications", "POST", body, {"Idempotency-Key": "order-42"})
    assert status == 200 and again["notification_id"] == n["notification_id"] and again["duplicate"]
    conflict = {**body, "variables": {**ORDER, "order_id": 7}}
    assert call(f"{base}/notifications", "POST", conflict, {"Idempotency-Key": "order-42"})[0] == 409
    assert call(f"{base}/worker/run", "POST") == (200, {"processed": 2})
    _, record = call(f"{base}/notifications/{n['notification_id']}")
    assert record["deliveries"]["email"]["status"] == "sent"
    _, stats = call(f"{base}/stats")
    assert stats["provider_sends"] == {"email": 1, "sms": 1, "push": 0}


def test_opt_outs_over_http(running):
    base, *_ = running
    call(f"{base}/users/bo", "PUT", {"email": "bo@example.com", "push_token": "t"})
    status, body = call(f"{base}/users/bo/opt-outs", "POST", {"category": "marketing"})
    assert status == 200 and body == {"opt_outs": [{"channel": None, "category": "marketing"}]}
    _, n = call(f"{base}/notifications", "POST",
                {"user_id": "bo", "template": "weekly_digest", "variables": {"name": "Bo", "count": 2}})
    assert {d["status"] for d in n["deliveries"].values()} == {"opted_out"}
    assert call(f"{base}/users/bo/opt-outs", "DELETE", {"category": "marketing"}) == (200, {"opt_outs": []})
    assert call(f"{base}/users/ghost/opt-outs", "POST", {"category": "x"})[0] == 404


def test_dead_letters_and_redrive_over_http(running):
    base, service, clock = running
    call(f"{base}/users/cy", "PUT", {"push_token": "tok-cy"})
    service.providers[Channel.PUSH].always_fail = True
    call(f"{base}/notifications", "POST", {"user_id": "cy", "template": "new_follower",
                                            "variables": {"follower": "ana"}})
    call(f"{base}/worker/run", "POST")
    clock.advance(1_000)
    call(f"{base}/worker/run", "POST")
    _, dead = call(f"{base}/dead-letters")
    assert [j["attempts"] for j in dead["jobs"]] == [2]
    service.providers[Channel.PUSH].always_fail = False
    status, job = call(f"{base}/dead-letters/{dead['jobs'][0]['job_id']}/redrive", "POST")
    assert status == 200 and job["attempts"] == 0
    assert call(f"{base}/worker/run", "POST") == (200, {"processed": 1})
    assert call(f"{base}/dead-letters") == (200, {"jobs": []})
    assert call(f"{base}/dead-letters/j999/redrive", "POST")[0] == 404


def test_errors_over_http(running):
    base, *_ = running
    call(f"{base}/users/ana", "PUT", {"email": "a@example.com"})
    assert call(f"{base}/notifications", "POST", {"user_id": "ana", "template": "order_shipped"})[0] == 400
    assert call(f"{base}/notifications", "POST", {"user_id": "ghost", "template": "order_shipped"})[0] == 404
    assert call(f"{base}/notifications", "POST", {"user_id": "ana", "template": "x"})[0] == 404
    assert call(f"{base}/notifications/n404")[0] == 404
    assert call(f"{base}/users/ana", "PUT", {"fax": "123"})[0] == 400
    assert call(f"{base}/users/ana", "PUT", {"quiet_start_minute": 5})[0] == 400
    assert call(f"{base}/notifications", "POST", [1])[0] == 400
    assert call(f"{base}/elsewhere")[0] == 404
