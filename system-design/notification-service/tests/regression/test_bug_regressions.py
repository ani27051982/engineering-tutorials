"""Named regressions: each test guards against one bug that is easy to reintroduce.

The test name says which bug. Read the docstring before "fixing" a failure.

Author: Animesh Kumar Dubey
"""

import threading

import pytest

from notifications import (
    Channel,
    DeliveryJob,
    DeliveryQueue,
    FakeClock,
    Message,
    NotificationService,
    Priority,
    RateLimiter,
    RetryPolicy,
    TemplateError,
    UserProfile,
    in_quiet_hours,
    render_text,
    sample_registry,
)

pytestmark = pytest.mark.regression

MIN = 60_000
DAY0 = 1_767_571_200_000
ORDER = {"name": "Ana", "order_id": 42, "eta": "Friday"}


def service(start_minute=12 * 60, **kwargs):
    """A service at ``start_minute`` (UTC) with one user who has quiet hours 22:00-07:00."""
    clock = FakeClock(DAY0 + start_minute * MIN)
    svc = NotificationService(clock, sample_registry(), **kwargs)
    svc.preferences.set_profile(UserProfile("ana", email="ana@example.com", phone="+15550100", push_token="t",
                                            quiet_start_minute=22 * 60, quiet_end_minute=7 * 60))
    return svc, clock


def test_quiet_hours_that_wrap_midnight_are_detected():
    """Bug: ``start <= minute < end`` only. For 22:00-07:00 that is never true,
    so night-time messages went out at 3 am."""
    p = UserProfile("a", quiet_start_minute=22 * 60, quiet_end_minute=7 * 60)
    assert in_quiet_hours(p, DAY0 + 3 * 60 * MIN)
    assert in_quiet_hours(p, DAY0 + 23 * 60 * MIN)


def test_quiet_hours_use_local_time_not_utc():
    """Bug: comparing quiet hours with the UTC minute of the day. A user in
    UTC-5 with quiet hours 22:00-07:00 was woken at 02:00 local (07:00 UTC)."""
    p = UserProfile("a", utc_offset_minutes=-300, quiet_start_minute=22 * 60, quiet_end_minute=7 * 60)
    assert in_quiet_hours(p, DAY0 + 7 * 60 * MIN)


def test_urgent_bypasses_quiet_hours_but_not_the_rate_limit():
    """Bug: "urgent skips all checks". Quiet hours should not delay a login code,
    but an attacker who can trigger login codes must not be able to flood a phone."""
    clock = FakeClock(DAY0 + 3 * 60 * MIN)  # 03:00, inside ana's quiet hours
    svc = NotificationService(clock, sample_registry(), rate_limiter=RateLimiter(clock, limit=2))
    svc.preferences.set_profile(UserProfile("ana", phone="+15550100", quiet_start_minute=22 * 60,
                                            quiet_end_minute=7 * 60))
    outcomes = [svc.send("ana", "login_code", {"code": str(i)}, ["sms"], "urgent")["deliveries"]["sms"]["status"]
                for i in range(3)]
    assert outcomes == ["queued", "queued", "rate_limited"]


def test_urgent_job_ready_later_still_overtakes_ready_low_priority_jobs():
    """Bug: one heap ordered by ``ready_at``. A backlog of digests that became
    ready earlier was served before a login code that became ready a moment later."""
    q = DeliveryQueue()
    for i in range(3):
        q.push(DeliveryJob(f"digest{i}", Message("n", "u", Channel.EMAIL, "a", None, "b"), Priority.LOW, 0))
    q.push(DeliveryJob("code", Message("n", "u", Channel.SMS, "p", None, "b"), Priority.URGENT, 10))
    assert q.pop_ready(10).job_id == "code"


def test_retry_waits_for_its_backoff_even_when_urgent():
    """Bug: one heap ordered by priority. An urgent job that had just failed was
    popped again at once, hammering a failing provider with no back-off."""
    q = DeliveryQueue()
    q.push(DeliveryJob("code", Message("n", "u", Channel.SMS, "p", None, "b"), Priority.URGENT, 1_000))
    assert q.pop_ready(999) is None


def test_concurrent_requests_with_one_idempotency_key_create_one_notification():
    """Bug: check-then-remember without a lock. Two retries arriving together
    both saw "new key" and the customer got two texts."""
    svc, _ = service()
    barrier = threading.Barrier(8)
    results = []

    def worker():
        barrier.wait()
        results.append(svc.send("ana", "order_shipped", ORDER, ["sms"], idempotency_key="order-42"))

    threads = [threading.Thread(target=worker) for _ in range(8)]
    for t in threads:
        t.start()
    for t in threads:
        t.join(10)
    assert len({r["notification_id"] for r in results}) == 1
    assert sum(not r["duplicate"] for r in results) == 1
    assert len(svc.queue) == 1


def test_template_error_on_one_channel_queues_nothing():
    """Bug: rendering inside the enqueue loop. Email was queued (and counted
    against the rate limit) before the SMS render failed, so the caller got an
    error, retried, and the user received the email twice."""
    svc, _ = service()
    with pytest.raises(TemplateError):
        svc.send("ana", "order_shipped", {"name": "Ana", "order_id": 42})  # no eta
    assert len(svc.queue) == 0
    assert svc.rate_limiter.remaining(("ana", "email")) == svc.rate_limiter.limit


def test_opt_out_after_scheduling_stops_a_deferred_message():
    """Bug: preferences checked only when the request was accepted. A digest
    deferred by quiet hours went out at 07:00 although the user unsubscribed at 23:30."""
    svc, clock = service(start_minute=23 * 60)
    nid = svc.send("ana", "weekly_digest", {"name": "Ana", "count": 3}, ["email"], "low")["notification_id"]
    clock.advance(30 * MIN)
    svc.preferences.opt_out("ana", category="marketing")
    svc.run_until_idle(clock.advance)
    assert svc.get(nid)["deliveries"]["email"]["status"] == "opted_out"
    assert svc.providers[Channel.EMAIL].sent == []


def test_permanent_provider_error_is_not_retried():
    """Bug: retrying every error. An invalid phone number was retried four
    times (four billable SMS attempts) before reaching the dead letter queue."""
    svc, clock = service()
    svc.providers[Channel.SMS].permanent_failures.add("+15550100")
    svc.send("ana", "order_shipped", ORDER, ["sms"])
    svc.run_until_idle(clock.advance)
    assert svc.providers[Channel.SMS].attempts == 1
    assert len(svc.dead_letters) == 1


def test_failed_job_is_never_dropped_silently():
    """Bug: giving up after the last retry without recording the job. Every
    failed delivery must end up either sent or in the dead letter queue."""
    svc, clock = service(retry=RetryPolicy(max_attempts=2))
    svc.providers[Channel.EMAIL].always_fail = True
    svc.send("ana", "order_shipped", ORDER)
    svc.run_until_idle(clock.advance)
    stats = svc.stats()
    assert stats["deliveries"]["dead_lettered"] == 1 and stats["deliveries"]["sent"] == 2
    assert stats["queued_jobs"] == 0


def test_backoff_does_not_build_huge_numbers_for_large_attempt_counts():
    """Bug: ``base * multiplier ** attempt`` then ``min(cap, ...)``. Attempt
    100,000 built a 30,000-digit integer before capping."""
    assert RetryPolicy(max_delay_ms=60_000).delay_ms(100_000) == 60_000


def test_rejected_messages_do_not_extend_the_rate_limit_window():
    """Bug: recording refused events in the sliding log. A user who kept
    triggering notifications stayed rate limited forever."""
    clock = FakeClock(0)
    limiter = RateLimiter(clock, limit=1, window_ms=1_000)
    assert limiter.allow("k")
    clock.advance(999)
    assert not limiter.allow("k")
    clock.advance(1)
    assert limiter.allow("k")


def test_template_cannot_reach_python_attributes():
    """Bug: rendering with ``str.format``. A template edited to contain
    ``{name.__class__.__mro__}`` leaked interpreter internals into messages."""
    assert render_text("{name.__class__}", {"name": "x"}) == "{name.__class__}"
