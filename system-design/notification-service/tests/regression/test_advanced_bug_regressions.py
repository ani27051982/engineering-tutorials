"""Regression tests for the "Going deeper" code: each test names a bug, most of them real ones
hit while building this lesson, and pins the behaviour that fixed it. Also checks the load-test
golden numbers keep the promises the README makes (no duplicates, fast OTPs).

Author: Animesh Kumar Dubey
"""

import json
import signal
import subprocess
import sys
import threading
from contextlib import contextmanager
from pathlib import Path

import pytest

from notifications.campaigns import Campaign, CampaignFanout, TokenBucket
from notifications.channels import Channel, Message, ProviderError
from notifications.clock import FakeClock
from notifications.delivery import RetryPolicy
from notifications.http_api import make_server, route_of
from notifications.partitioning import ConsumerGroup, StaleGeneration, stable_hash
from notifications.pipeline import (
    CallResult,
    DeliveryPipeline,
    EventLoop,
    PipelineConfig,
    PoolSpec,
    ProviderModel,
    ProviderSpec,
)
from notifications.preferences import UserProfile
from notifications.providers import (
    CLOSED,
    HALF_OPEN,
    CircuitBreaker,
    ProviderRouter,
    ProviderState,
    RoutedProvider,
    ScriptedProvider,
)
from notifications.receipts import ReceiptTracker
from notifications.service import NotificationService
from notifications.templates import sample_registry

pytestmark = pytest.mark.regression

GOLDEN = Path(__file__).parent / "golden"


@contextmanager
def finishes_within(seconds):
    """Fail instead of hanging: the two float bugs below turned into endless loops."""
    def boom(*_):
        raise TimeoutError(f"did not finish within {seconds} s (endless loop?)")
    old = signal.signal(signal.SIGALRM, boom)
    signal.alarm(seconds)
    try:
        yield
    finally:
        signal.alarm(0)
        signal.signal(signal.SIGALRM, old)


def small_pipeline(cfg, models, channel="sms", pool=PoolSpec(("sms",), 4, 1, 8)):
    loop = EventLoop()
    return loop, DeliveryPipeline(loop, cfg, {"p": pool}, {channel: [ProviderSpec(m, w, 8) for m, w in models]})


# -- receipts -----------------------------------------------------------------------------

def test_empty_receipt_tracker_is_not_replaced_by_a_new_one():
    """Bug: ``tracker or ReceiptTracker()``. An empty tracker has len 0, so it is falsy, and the
    pipeline silently used a fresh one: the caller's tracker never saw a callback."""
    mine = ReceiptTracker("last")
    loop = EventLoop()
    pipe = DeliveryPipeline(loop, PipelineConfig("t"), {"p": PoolSpec(("sms",), 4, 1, 8)},
                            {"sms": [ProviderSpec(ProviderModel("sms-a", 10))]}, mine)
    assert pipe.tracker is mine
    pipe.submit("otp", "sms", "ana", dedup_key="n1:sms")
    loop.run()
    assert len(mine) == 1 and mine.status("n1:sms") == "delivered"


def test_late_sent_callback_does_not_overwrite_delivered():
    """Bug: last-writer-wins. "sent" posted late by the provider moved a delivered message back."""
    t = ReceiptTracker()
    t.register_send("n1:sms", "sms", "SM1", 0)
    t.on_callback("sms", "SM1", "delivered", 900, "cb2")
    assert t.on_callback("sms", "SM1", "sent", 100, "cb1") == "stale"
    assert t.status("n1:sms") == "delivered"


def test_callback_before_send_record_is_parked_not_dropped():
    """Bug: the webhook can beat the worker's own write; dropping it lost the delivery forever."""
    t = ReceiptTracker()
    assert t.on_callback("sms", "SM7", "delivered", 300, "x") == "parked"
    t.register_send("n7:sms", "sms", "SM7", 200)
    assert t.status("n7:sms") == "delivered"


# -- routing and breakers -----------------------------------------------------------------

def test_429_does_not_open_the_breaker():
    """Bug: counting 429s as failures opened the breaker on a healthy provider that was only
    pacing us, sending every OTP to the backup during a campaign."""
    b = CircuitBreaker(min_calls=2, window=2)
    r = ProviderRouter([ProviderState("a", breaker=b)])
    for t in range(10):
        name = r.acquire(t * 1_000)
        r.release(name, t * 1_000, "throttled", retry_after_ms=500)
    assert b.state(10_000) == CLOSED and r.providers["a"].throttled == 10


def test_bulk_cannot_take_the_last_provider_slot():
    """Bug: a campaign filled every connection to the provider and OTPs queued behind it."""
    r = ProviderRouter([ProviderState("a", max_in_flight=10, bulk_share=0.5)])
    bulk = [r.acquire(0, bulk=True) for _ in range(10)]
    assert bulk.count("a") == 5
    assert all(r.acquire(0) == "a" for _ in range(5))


def test_untried_providers_unavailable_backs_off_instead_of_stalling_worker():
    """Bug: a job that had failed on sms-b while sms-a's breaker was open made the worker wait
    for the breaker (10 s) and every other job of that worker waited with it."""
    cfg = PipelineConfig("t", breaker_open_ms=10_000)
    a = ProviderModel("sms-a", 50, jitter_ms=5, outages=((0, 60_000, "refuse"),))
    b = ProviderModel("sms-b", 50, jitter_ms=5, error_rate=0.2, seed=9)
    loop, pipe = small_pipeline(cfg, [(a, 1), (b, 1)])
    for i in range(300):
        loop.at(i * 20, pipe.submit, "otp", "sms", f"user{i}")
    with finishes_within(20):
        loop.run()
    assert pipe.counts["done"] == 300
    assert pipe.latency["otp"].quantile(0.5) < 150  # most OTPs are one call away, not 10 s


def test_reconcile_deadline_compared_with_floats_does_not_spin():
    """Bug: ``now - since < window`` was true while ``since + window <= now``; the job was retried
    "at the deadline", which was not in the future, and the worker popped it forever."""
    since, now = 3576.9629731114446, 8576.962973111444
    assert now - since < 5_000 and since + 5_000 <= now  # the float trap itself
    cfg = PipelineConfig("t")
    a = ProviderModel("sms-a", 50, jitter_ms=5, ambiguous_rate=0.3, read_timeout_ms=1_000, seed=3)
    b = ProviderModel("sms-b", 50, jitter_ms=5, seed=4)
    loop, pipe = small_pipeline(cfg, [(a, 1), (b, 1)])
    for i in range(300):
        loop.at(i * 5, lambda i=i: pipe.submit("otp", "sms", f"user{i}", dedup_key=f"otp{i}:sms"))
    with finishes_within(20):
        loop.run()
    assert pipe.counts["done"] == 300 and pipe.duplicates() == 0


def test_token_bucket_float_rounding_does_not_spin():
    """Bug: after waiting the advertised time the bucket held 499.99999999998 of 500 tokens; the
    fan-out waited 1e-13 ms again, which is the same instant, forever."""
    b = TokenBucket(17_000, 500, 44485.41887258536)
    b.take(500, 44485.41887258536)
    t = 44488.12249597785
    t += b.wait_ms(500, t)
    assert b.wait_ms(500, t) == 0.0 and b.take(500, t)


@pytest.mark.parametrize("second", ["error", "ambiguous"])
def test_job_that_fails_again_after_a_read_timeout_waits_and_then_fails_over(second):
    """Bug: after a timeout the job was tied to its provider. When that one then refused every call,
    the job was put back for "now" and sent to it again: all 8 attempts were gone in 30 ms and the
    login code was dead-lettered while the second provider was healthy. With a provider that kept
    timing out the job never failed over either."""
    a, b = ProviderModel("sms-a", 50, jitter_ms=5), ProviderModel("sms-b", 50, jitter_ms=5)
    calls = []

    def hanging_then_broken(key, recipients, now):
        calls.append(now)
        first = len(calls) == 1
        return CallResult(2_000.0 if first or second == "ambiguous" else 5.0, "ambiguous" if first else second)

    a.call = hanging_then_broken
    loop, pipe = small_pipeline(PipelineConfig("t"), [(a, 1_000), (b, 1)])
    pipe.submit("otp", "sms", "ana", dedup_key="n1:sms")
    with finishes_within(20):
        loop.run()
    assert pipe.counts["done"] == 1 and pipe.counts["dead_lettered"] == 0
    assert len(calls) == 2 and pipe.calls["sms-b"]["ok"] == 1 and pipe.counts["failovers"] == 1
    # The second provider gets it only when the receipt window after the last timeout is over.
    last_timeout = calls[0 if second == "error" else 1] + 2_000
    assert last_timeout + 5_000 <= loop.now


def test_breaker_ignores_the_result_of_a_call_older_than_its_state():
    """Bug: a slow call from before the outage that ended in the half-open state was taken for the
    probe. Its success closed the breaker although nobody had tried the provider again."""
    for late_result in ("record_success", "record_failure"):
        b = CircuitBreaker(min_calls=2, window=2, open_ms=1_000, half_open_probes=1)
        assert b.allow(0)  # the slow call
        for t in (1, 2):
            b.allow(t)
            b.record_failure(t, started=t)
        assert b.state(1_002) == HALF_OPEN
        getattr(b, late_result)(1_002, started=0)
        assert b.state(1_002) == HALF_OPEN
        assert b.allow(1_002) and not b.allow(1_002)  # exactly one probe
        b.record_success(1_050, started=1_002)
        assert b.state(1_050) == CLOSED


def test_probe_counts_although_the_clock_has_stepped_back():
    """Bug: a probe that began "before" the half-open state, because the wall clock had been set back
    in between, was taken for an old call. Its slot never came back and the breaker stayed half-open."""
    b = CircuitBreaker(min_calls=1, window=1, open_ms=1_000, half_open_probes=1)
    b.record_failure(0, started=0)
    assert b.state(2_000) == HALF_OPEN
    assert b.allow(1_500)  # an NTP correction of half a second
    b.record_success(1_510, started=1_500)
    assert b.state(1_510) == CLOSED


class HonestSms(ScriptedProvider):
    """Drops repeated keys like a provider with idempotency keys, and can lose the answer after sending."""

    def __init__(self, clock, name):
        super().__init__(Channel.SMS, clock, name)
        self.lose_answers = 0
        self.error = ProviderError("read timed out", ambiguous=True)
        self.keys = {}

    def send(self, message):
        key = (message.notification_id, message.channel)
        if self.always_fail or key not in self.keys:
            self.keys[key] = super().send(message)
        if self.lose_answers:
            self.lose_answers -= 1
            raise self.error
        return self.keys[key]


def two_sms_providers(retry=None, **limits):
    """A service whose SMS channel has sms-a (nearly all the traffic) and sms-b."""
    clock = FakeClock(1_767_614_400_000)
    a, b = HonestSms(clock, "sms-a"), HonestSms(clock, "sms-b")
    router = ProviderRouter([ProviderState("sms-a", weight=1_000, **limits), ProviderState("sms-b", weight=1)])
    svc = NotificationService(clock, sample_registry(), retry=retry,
                              providers={Channel.SMS: RoutedProvider(Channel.SMS, [a, b], router, clock)})
    svc.preferences.set_profile(UserProfile("ana", phone="+15550100"))

    def send_code():
        return svc.send("ana", "login_code", {"code": "123456"}, ["sms"], "urgent")["notification_id"]
    return svc, clock, a, b, send_code


@pytest.mark.parametrize("error", [ProviderError("read timed out", ambiguous=True), ConnectionResetError("peer")])
def test_routed_provider_does_not_fail_over_after_a_read_timeout(error):
    """Bug: RoutedProvider took a timeout for a definite failure and went to the next provider in the
    same attempt. If the first one had sent the code, the user got it twice."""
    svc, clock, a, b, send_code = two_sms_providers()
    a.lose_answers, a.error = 1, error
    nid = send_code()
    svc.run_until_idle(clock.advance)
    assert svc.get(nid)["deliveries"]["sms"]["status"] == "sent"
    assert len(a.sent) == 1 and b.sent == []  # the retry went to sms-a, which knew the key


def test_routed_provider_fails_over_when_the_window_after_a_timeout_is_over():
    """The other side of the test above: a provider that stays down must not keep the message."""
    svc, clock, a, b, send_code = two_sms_providers()
    a.lose_answers = 1
    nid, start = send_code(), clock.now_ms()
    svc.process_due()
    a.always_fail = True
    svc.run_until_idle(clock.advance)
    assert svc.get(nid)["deliveries"]["sms"]["status"] == "sent"
    assert len(b.sent) == 1 and b.sent[0]["at"] >= start + 5_000
    assert a.attempts == 2 and svc.providers[Channel.SMS]._timeouts == {}


def test_unexpected_exception_gives_the_provider_slot_back():
    """Bug: only ProviderError released the slot. After ``max_in_flight`` connection resets the
    provider counted as full for ever."""
    svc, clock, a, _, send_code = two_sms_providers(retry=RetryPolicy(max_attempts=1), max_in_flight=2)
    a.lose_answers, a.error = 3, ConnectionResetError("peer")
    for _ in range(3):
        send_code()
        svc.process_due()
    router = svc.providers[Channel.SMS].router
    assert router.providers["sms-a"].in_flight == 0 and a.attempts == 3


@pytest.mark.parametrize("routed", [False, True])
def test_429_in_the_service_waits_for_retry_after_and_costs_no_attempt(routed):
    """Bug: the service ignored Retry-After and counted every 429, or "all unavailable", as a failed
    attempt. With Retry-After 30 s a message was dead-lettered after 7 s without a real failure."""
    svc, clock, a, _, send_code = two_sms_providers()
    if routed:
        svc.providers[Channel.SMS] = RoutedProvider(Channel.SMS, [a], ProviderRouter([ProviderState("sms-a")]), clock)
    else:
        svc.providers[Channel.SMS] = a
    a.throttle_next(6, retry_after_ms=30_000)
    nid, start = send_code(), clock.now_ms()
    svc.run_until_idle(clock.advance)
    record = svc.get(nid)["deliveries"]["sms"]
    assert (record["status"], record["attempts"]) == ("sent", 1)
    assert a.attempts == 7 and record["sent_at"] == start + 6 * 30_000


def test_routed_provider_runs_calls_side_by_side():
    """Bug: one lock was held during the call, so a channel never had more than one call in flight
    and ``max_in_flight`` could not matter."""
    clock = FakeClock(0)
    together = threading.Barrier(2)

    class Meeting(ScriptedProvider):
        def send(self, message):
            together.wait(10)  # needs a second call in flight; otherwise BrokenBarrierError
            return super().send(message)

    routed = RoutedProvider(Channel.SMS, [Meeting(Channel.SMS, clock, "sms-a")],
                            ProviderRouter([ProviderState("sms-a", max_in_flight=2)]), clock)
    failures = []

    def call(n):
        try:
            routed.send(Message(f"n{n}", "ana", Channel.SMS, "+1", None, "code"))
        except Exception as err:  # noqa: BLE001 - reported below
            failures.append(err)

    threads = [threading.Thread(target=call, args=(n,)) for n in range(2)]
    for t in threads:
        t.start()
    for t in threads:
        t.join(20)
    assert failures == [] and len(routed.sent) == 2


# -- crashes, rebalancing, campaigns -------------------------------------------------------

def test_crash_after_send_does_not_duplicate_with_dedup_key():
    """Bug: a worker that died between the provider's accept and the ack sent the SMS again."""
    cfg = PipelineConfig("t", crash_rate=0.5, visibility_timeout_ms=1_000)
    loop, pipe = small_pipeline(cfg, [(ProviderModel("sms-a", 40, jitter_ms=5), 1)])
    for i in range(100):
        loop.at(i * 10, lambda i=i: pipe.submit("otp", "sms", f"u{i}", dedup_key=f"otp{i}:sms"))
    loop.run()
    assert pipe.counts["crashes"] > 20 and pipe.duplicates() == 0


def test_zombie_worker_after_rebalance_is_fenced():
    """Bug: a worker paused through a rebalance woke up and kept sending for a partition that
    now belongs to someone else, so two workers sent the same user's messages."""
    group = ConsumerGroup(8)
    group.rebalance(["w0", "w1"])
    lease = group.lease(group.partitions_of("w1")[0])
    group.rebalance(["w0"])
    with pytest.raises(StaleGeneration):
        group.check(lease)


def test_campaign_resume_after_crash_reuses_batch_keys():
    """Bug: batch keys from a counter of emitted batches gave a re-sent batch a new key after a
    restart, and 500 users got the sale twice."""
    c = Campaign("sale", 3_000, 500)
    first = CampaignFanout(c)
    first.next_batch()
    first.commit()
    lost = first.next_batch().dedup_key  # crashed before commit
    again = CampaignFanout(c, checkpoint=first.checkpoint).next_batch().dedup_key
    assert lost == again == "sale:1"


def test_stable_hash_is_not_pythons_randomised_hash():
    """Bug: ``hash(user_id) % P`` differs between processes (PYTHONHASHSEED), so two API servers
    put one user's messages in different partitions and ordering was lost."""
    code = "from notifications.partitioning import stable_hash; print(stable_hash('user-42'))"
    outs = set()
    for seed in ("1", "2"):
        out = subprocess.run([sys.executable, "-c", code], capture_output=True, text=True, check=True,
                             cwd=Path(__file__).parents[2], env={"PYTHONHASHSEED": seed, "PYTHONPATH": "."})
        outs.add(int(out.stdout))
    assert outs == {stable_hash("user-42")}


# -- HTTP and metrics ----------------------------------------------------------------------

def test_http_handler_disables_nagle_so_keep_alive_is_not_delayed():
    """Bug: without TCP_NODELAY a keep-alive client waited ~40 ms per request (Nagle plus delayed
    ACK), which looked like a slow service in the load test."""
    server = make_server(NotificationService())
    try:
        assert server.RequestHandlerClass.disable_nagle_algorithm is True
    finally:
        server.server_close()


def test_metric_labels_use_route_templates_not_ids():
    """Bug: labelling requests by raw path made one time series per notification id."""
    assert route_of(["notifications", "n123"]) == route_of(["notifications", "n999"]) == "/notifications/{id}"
    assert route_of(["notifications", "n1", "receipts"]) == "/notifications/{id}/receipts"


# -- the load-test golden numbers keep the README's promises -------------------------------

def test_load_simulation_golden_keeps_its_invariants():
    sim = json.loads((GOLDEN / "load_simulation.json").read_text())
    rows = {r["config"][:1]: r for r in sim["main"]["rows"]}
    assert all(r["duplicates"] == 0 for r in sim["main"]["rows"])
    full = rows["4"]
    assert full["otp_ms"]["p99"] < 500 and full["ordering_violations"] == 0 and full["dead_lettered"] == 0
    assert full["campaign_recipients"] == 980_000 and full["campaign_s"] < 60
    assert rows["1"]["otp_ms"]["p99"] > 10_000  # the naive design: OTPs behind the campaign
    assert rows["3"]["otp_ms"]["p99"] > full["otp_ms"]["p99"]  # breakers help during the outage
    exact = {r["config"]: r for r in sim["exactly_once"]["rows"]}
    assert exact["full design"]["ordering_violations"] == 0  # through crashes, timeouts and failover
    assert exact["full design"]["duplicates"] == 0 and exact["no dedup keys, retry anywhere"]["duplicates"] > 0
    assert exact["no per-user ordering"]["ordering_violations"] > 0
    assert "sent" in exact["receipts merged last-writer-wins"]["final_status"]
    times = [r["campaign_s"] for r in sim["scaling"]["rows"]]
    assert times == sorted(times, reverse=True)  # more partitions and workers, faster
