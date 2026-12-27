"""Named regressions: each test guards against one bug that is easy to reintroduce.

The test name says which bug. Read the docstring before "fixing" a failure.

Author: Animesh Kumar Dubey
"""

import itertools
import threading

import pytest

from notifications import (
    Channel,
    DeliveryJob,
    DeliveryQueue,
    FakeClock,
    FakeProvider,
    IdempotencyStore,
    Message,
    NotificationService,
    PreferenceStore,
    Priority,
    RateLimiter,
    ReceiptTracker,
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
    # The gap between check and remember is too short to be hit by chance, so hold it open: whoever
    # sees a new key waits until a second thread has seen it too. With the lock that never happens
    # and the wait just ends. Without the lock two threads pass here together and the test fails.
    seen_as_new, second_check = [], threading.Event()
    real_lookup = svc.dedup.lookup

    def slow_lookup(key, request_fingerprint):
        found = real_lookup(key, request_fingerprint)
        if found is None:
            seen_as_new.append(key)
            if len(seen_as_new) > 1:
                second_check.set()
            second_check.wait(0.5)
        return found

    svc.dedup.lookup = slow_lookup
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


# -- the worker ----------------------------------------------------------------------------

def test_unexpected_exception_from_a_provider_client_does_not_lose_the_job():
    """Bug: only ProviderError was caught. A real HTTP client raises TimeoutError or
    ConnectionResetError; the job had already left the queue, so it was gone and its
    status said "queued" forever."""
    class Broken(FakeProvider):
        def send(self, message):
            self.attempts += 1
            raise TimeoutError("read timed out")

    svc, clock = service(retry=RetryPolicy(max_attempts=2))
    svc.providers[Channel.SMS] = Broken(Channel.SMS, clock)
    nid = svc.send("ana", "order_shipped", ORDER, ["sms"])["notification_id"]
    assert svc.process_due() == 1
    assert svc.get(nid)["deliveries"]["sms"]["status"] == "retrying" and len(svc.queue) == 1
    svc.run_until_idle(clock.advance)
    record = svc.get(nid)["deliveries"]["sms"]
    assert (record["status"], record["attempts"]) == ("dead_lettered", 2)
    assert "TimeoutError: read timed out" in record["last_error"] and len(svc.dead_letters) == 1


def test_backoff_starts_when_the_call_failed_not_when_it_began():
    """Bug: the next attempt was planned from the start of the call. After a 10 s timeout a
    back-off of 1 s was already over, so a struggling provider was called again at once."""
    class Slow(FakeProvider):
        def send(self, message):
            self.clock.advance(10_000)
            return super().send(message)

    svc, clock = service()
    svc.providers[Channel.SMS] = Slow(Channel.SMS, clock)
    svc.providers[Channel.SMS].fail_next(1)
    svc.send("ana", "order_shipped", ORDER, ["sms"])
    assert svc.process_due() == 1  # the old code made the second attempt in the same run
    assert svc.queue.next_ready_at() == clock.now_ms() + 1_000


def test_retry_and_redrive_wait_for_the_end_of_quiet_hours():
    """Bug: quiet hours were checked only when the request was accepted. A retry of a 21:59
    message went out after 22:00, and a dead letter redriven at 03:00 woke the user."""
    svc, clock = service(start_minute=21 * 60 + 59, retry=RetryPolicy(max_attempts=2))
    clock.advance(59_500)  # 21:59:59.5
    sms = svc.providers[Channel.SMS]
    sms.fail_next(1)
    nid = svc.send("ana", "order_shipped", ORDER, ["sms"])["notification_id"]
    svc.process_due()
    clock.advance(1_000)  # the back-off ends at 22:00:00.5
    svc.process_due()
    record = svc.get(nid)["deliveries"]["sms"]
    seven = DAY0 + (24 + 7) * 60 * MIN
    assert (record["status"], record["ready_at"], record["attempts"]) == ("scheduled", seven, 1)
    svc.run_until_idle(clock.advance)
    assert [s["at"] for s in sms.sent] == [seven]

    svc, clock = service()
    sms = svc.providers[Channel.SMS]
    sms.permanent_failures.add("+15550100")
    svc.send("ana", "order_shipped", ORDER, ["sms"])
    svc.process_due()
    sms.permanent_failures.clear()
    clock.set(DAY0 + (24 + 3) * 60 * MIN)  # 03:00
    svc.redrive(svc.dead_letters.jobs()[0].job_id)
    svc.process_due()
    assert sms.sent == []
    svc.run_until_idle(clock.advance)
    assert [s["at"] for s in sms.sent] == [seven]


def test_slow_worker_does_not_overwrite_the_result_of_the_next_attempt():
    """Bug: the job went back into the queue before its record was written. Another worker could
    finish the retry in between, and then "retrying" was written over "sent" for good."""
    svc, clock = service()
    svc.providers[Channel.SMS].fail_next(1)
    nid = svc.send("ana", "order_shipped", ORDER, ["sms"])["notification_id"]
    push = svc.queue.push

    def push_and_let_another_worker_run(job):
        push(job)
        svc.queue.push = push
        clock.advance(1_000)
        assert svc.process_due() == 1

    svc.queue.push = push_and_let_another_worker_run
    svc.process_due()
    assert len(svc.providers[Channel.SMS].sent) == 1
    assert svc.get(nid)["deliveries"]["sms"]["status"] == "sent"


# -- memory --------------------------------------------------------------------------------

def test_expired_idempotency_keys_leave_memory():
    """Bug: an expired key was dropped only when the same key came again, which is just what does
    not happen. The store grew with every request ever made."""
    clock = FakeClock(0)
    store = IdempotencyStore(clock, ttl_ms=1_000)
    for i in range(500):
        store.remember(f"k{i}", "f", f"n{i}")
    clock.advance(1_000)
    store.remember("new", "f", "n500")
    assert len(store) == 1


def test_idle_users_leave_the_rate_limiter():
    """Bug: one log per (user, channel) was kept for ever, also for users seen once."""
    clock = FakeClock(0)
    limiter = RateLimiter(clock, limit=2, window_ms=1_000)
    limiter.allow(("busy", "sms"))
    for i in range(500):
        limiter.allow((f"u{i}", "sms"))
    clock.advance(600)
    limiter.allow(("busy", "sms"))
    clock.advance(400)
    assert limiter.allow(("new", "sms"))
    assert len(limiter._logs) == 2  # "busy" (its last message is 400 ms old) and "new"
    assert limiter.remaining(("busy", "sms")) == 1


def test_unmatched_receipts_cannot_fill_memory():
    """Bug: callbacks for unknown message ids were parked for ever, and anyone can post those."""
    tracker = ReceiptTracker(max_parked=100, max_callback_ids=200)
    tracker.register_send("n1:sms", "sms", "SM1", 0)
    tracker.on_callback("sms", "SM1", "delivered", 5, "cb-first")
    for i in range(1_000):
        assert tracker.on_callback("sms", f"bogus{i}", "sent", 0, f"cb{i}") == "parked"
    assert len(tracker._parked) == 100 and len(tracker._seen_callbacks) == 200
    # The forgotten callback id of a real message does no harm: the merge ignores the repeat.
    assert tracker.on_callback("sms", "SM1", "delivered", 5, "cb-first") == "stale"
    tracker.register_send("n2:sms", "sms", "bogus999", 1)
    assert tracker.status("n2:sms") == "sent" and tracker._parked_count == 99


# -- receipts and input ----------------------------------------------------------------------

def test_two_final_receipts_with_the_same_time_end_the_same_in_any_order():
    """Bug: "delivered" and "failed" have the same rank. With the same event time the first one to
    arrive won, so two replicas that saw them in a different order disagreed for ever."""
    finals = set()
    for order in itertools.permutations([("sent", 100), ("delivered", 900), ("failed", 900), ("bounced", 900)]):
        tracker = ReceiptTracker()
        tracker.register_send("n1:sms", "sms", "SM1", 0)
        for status, at in order:
            tracker.on_callback("sms", "SM1", status, at)
        finals.add(tracker.status("n1:sms"))
    assert len(finals) == 1


def test_callback_ids_of_two_providers_do_not_clash():
    """Bug: one set of callback ids for all providers. Ids are unique per provider only; an email
    callback with an id the SMS provider had used was dropped as a duplicate."""
    tracker = ReceiptTracker()
    tracker.register_send("n1:sms", "sms", "SM1", 0)
    tracker.register_send("n1:email", "email", "EM1", 0)
    assert tracker.on_callback("sms", "SM1", "delivered", 5, "1") == "applied"
    assert tracker.on_callback("email", "EM1", "delivered", 5, "1") == "applied"
    assert tracker.status("n1:email") == "delivered"


def test_empty_channel_or_category_is_not_stored_as_an_opt_out():
    """Bug: ``channel and Channel(channel)`` let "" through. It was stored but matches nothing, so
    the user believed they had opted out. A number as category broke the sorted list for good."""
    prefs = PreferenceStore()
    for wrong in ({"channel": ""}, {"category": ""}, {"category": 5}, {"channel": 0, "category": "marketing"}):
        with pytest.raises(ValueError):
            prefs.opt_out("ana", **wrong)
        with pytest.raises(ValueError):
            prefs.opt_in("ana", **wrong)
    assert prefs.opt_outs("ana") == []


@pytest.mark.parametrize("fields", [{"email": 123}, {"phone": ["+1"]}, {"utc_offset_minutes": None},
                                    {"utc_offset_minutes": 0.5}, {"quiet_start_minute": True, "quiet_end_minute": 5}])
def test_profile_fields_of_the_wrong_type_are_refused(fields):
    """Bug: a number was accepted as an email address and messages were "sent" to it."""
    with pytest.raises(ValueError):
        UserProfile("ana", **fields)


def test_sms_with_a_character_outside_gsm7_is_limited_to_70():
    """Bug: every SMS could have 160 characters. One letter like ą or an emoji switches the text to
    an encoding with 70 characters per segment, so a "short enough" text was billed three times."""
    registry = sample_registry()

    def eta(text):
        return registry.render("order_shipped", Channel.SMS, {"order_id": 1, "eta": text})[1]

    frame = len(eta(""))
    assert eta("é" * (160 - frame))  # é is in the GSM-7 alphabet
    assert eta("ą" * (70 - frame))
    for too_long in ("é" * (161 - frame), "ą" * (71 - frame), "\U0001f600" * 22, "€" * 67):
        with pytest.raises(TemplateError):
            eta(too_long)
