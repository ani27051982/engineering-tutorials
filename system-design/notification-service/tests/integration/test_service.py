"""Integration: templates, preferences, dedup, throttling and delivery in one service.

Author: Animesh Kumar Dubey
"""

import pytest

from notifications import (
    Channel,
    FakeClock,
    IdempotencyConflict,
    NotificationService,
    RateLimiter,
    RetryPolicy,
    TemplateError,
    UserProfile,
    sample_registry,
)

pytestmark = pytest.mark.integration

MIN = 60_000
DAY0 = 1_767_571_200_000  # 2026-01-05 00:00 UTC
ORDER = {"name": "Ana", "order_id": 42, "eta": "Friday"}


@pytest.fixture
def env():
    clock = FakeClock(DAY0 + 12 * 60 * MIN)  # noon UTC
    svc = NotificationService(clock, sample_registry(), rate_limiter=RateLimiter(clock, limit=3, window_ms=60 * MIN),
                              retry=RetryPolicy(max_attempts=3, base_delay_ms=1_000))
    svc.preferences.set_profile(UserProfile("ana", email="ana@example.com", phone="+15550100", push_token="tok-ana",
                                            quiet_start_minute=22 * 60, quiet_end_minute=7 * 60))
    svc.preferences.set_profile(UserProfile("bo", email="bo@example.com"))
    return svc, clock


def test_one_send_fans_out_to_every_channel_and_is_delivered(env):
    svc, clock = env
    result = svc.send("ana", "order_shipped", ORDER)
    assert result["duplicate"] is False
    assert {c: d["status"] for c, d in result["deliveries"].items()} == {"email": "queued", "sms": "queued",
                                                                        "push": "queued"}
    assert svc.process_due() == 3
    sent = svc.providers[Channel.EMAIL].sent[0]
    assert sent["subject"] == "Order 42 has shipped" and sent["to"] == "ana@example.com"
    assert svc.get(result["notification_id"])["deliveries"]["sms"]["status"] == "sent"


def test_missing_address_and_opt_out_are_recorded_not_errors(env):
    svc, _ = env
    svc.preferences.opt_out("bo", category="orders")
    result = svc.send("bo", "order_shipped", ORDER)
    assert {c: d["status"] for c, d in result["deliveries"].items()} == {"email": "opted_out", "sms": "opted_out",
                                                                        "push": "opted_out"}
    svc.preferences.opt_in("bo", category="orders")
    result = svc.send("bo", "order_shipped", ORDER)
    assert [d["status"] for d in result["deliveries"].values()] == ["queued", "no_address", "no_address"]


def test_idempotency_key_returns_the_original_and_queues_nothing(env):
    svc, _ = env
    first = svc.send("ana", "order_shipped", ORDER, idempotency_key="order-42")
    again = svc.send("ana", "order_shipped", ORDER, idempotency_key="order-42")
    assert again["duplicate"] is True and again["notification_id"] == first["notification_id"]
    assert len(svc.queue) == 3
    with pytest.raises(IdempotencyConflict):
        svc.send("ana", "order_shipped", {**ORDER, "order_id": 43}, idempotency_key="order-42")


def test_quiet_hours_defer_but_urgent_goes_now(env):
    svc, clock = env
    clock.set(DAY0 + 23 * 60 * MIN)  # 23:00 UTC, ana is in quiet hours
    normal = svc.send("ana", "order_shipped", ORDER, channels=["push"])
    urgent = svc.send("ana", "login_code", {"code": "123456"}, channels=["sms"], priority="urgent")
    assert normal["deliveries"]["push"]["status"] == "scheduled"
    assert normal["deliveries"]["push"]["ready_at"] == DAY0 + 31 * 60 * MIN  # 07:00 next day
    assert urgent["deliveries"]["sms"]["status"] == "queued"
    assert svc.process_due() == 1
    svc.run_until_idle(clock.advance)
    assert svc.get(normal["notification_id"])["deliveries"]["push"]["sent_at"] == DAY0 + 31 * 60 * MIN


def test_rate_limit_drops_extra_messages_per_user_and_channel(env):
    svc, _ = env
    statuses = [svc.send("ana", "new_follower", {"follower": f"f{i}"})["deliveries"]["push"]["status"]
                for i in range(5)]
    assert statuses == ["queued"] * 3 + ["rate_limited"] * 2
    assert svc.send("bo", "weekly_digest", {"name": "Bo", "count": 3}, channels=["email"])["deliveries"]["email"][
        "status"] == "queued"


def test_transient_failures_retry_with_backoff_then_succeed(env):
    svc, clock = env
    svc.providers[Channel.SMS].fail_next(2)
    start = clock.now_ms()
    nid = svc.send("ana", "order_shipped", ORDER, channels=["sms"])["notification_id"]
    svc.run_until_idle(clock.advance)
    record = svc.get(nid)["deliveries"]["sms"]
    assert record["status"] == "sent" and record["attempts"] == 3
    assert record["sent_at"] == start + 1_000 + 2_000


def test_provider_down_ends_in_dead_letter_queue_and_redrive_delivers(env):
    svc, clock = env
    svc.providers[Channel.EMAIL].always_fail = True
    nid = svc.send("bo", "weekly_digest", {"name": "Bo", "count": 3}, channels=["email"])["notification_id"]
    svc.run_until_idle(clock.advance)
    record = svc.get(nid)["deliveries"]["email"]
    assert record["status"] == "dead_lettered" and record["attempts"] == 3
    [parked] = svc.dead_letters.jobs()
    assert [e["at"] - parked.errors[0]["at"] for e in parked.errors] == [0, 1_000, 3_000]
    svc.providers[Channel.EMAIL].always_fail = False
    svc.redrive(parked.job_id)
    svc.process_due()
    assert svc.get(nid)["deliveries"]["email"]["status"] == "sent"
    assert len(svc.dead_letters) == 0


def test_permanent_error_skips_retries(env):
    svc, clock = env
    svc.providers[Channel.SMS].permanent_failures.add("+15550100")
    nid = svc.send("ana", "order_shipped", ORDER, channels=["sms"])["notification_id"]
    svc.run_until_idle(clock.advance)
    assert svc.get(nid)["deliveries"]["sms"]["attempts"] == 1
    assert svc.get(nid)["deliveries"]["sms"]["status"] == "dead_lettered"


def test_channel_without_a_provider_is_dead_lettered_at_once(env):
    svc, clock = env
    del svc.providers[Channel.SMS]
    nid = svc.send("ana", "order_shipped", ORDER, channels=["sms"])["notification_id"]
    svc.run_until_idle(clock.advance)
    record = svc.get(nid)["deliveries"]["sms"]
    assert (record["status"], record["attempts"]) == ("dead_lettered", 1) and "no provider" in record["last_error"]


def test_bad_requests_leave_no_trace(env):
    svc, _ = env
    with pytest.raises(TemplateError):
        svc.send("ana", "order_shipped", {"name": "Ana"})
    with pytest.raises(TemplateError):
        svc.send("ana", "new_follower", {"follower": "x"}, channels=["email"])
    with pytest.raises(KeyError):
        svc.send("ghost", "order_shipped", ORDER)
    with pytest.raises(KeyError):
        svc.send("ana", "nope", {})
    with pytest.raises(ValueError):
        svc.send("ana", "order_shipped", ORDER, channels=["sms", "sms"])
    with pytest.raises(ValueError):
        svc.send("ana", "order_shipped", ORDER, priority="whenever")
    assert len(svc.queue) == 0 and svc.stats()["notifications"] == 0
    assert svc.rate_limiter.remaining(("ana", "sms")) == 3
    assert svc.send("ana", "order_shipped", ORDER)["notification_id"] == "n1"  # no ID was used up
