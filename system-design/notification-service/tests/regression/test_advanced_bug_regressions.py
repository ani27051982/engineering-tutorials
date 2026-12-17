"""Regression tests for the "Going deeper" code: each test names a bug, most of them real ones
hit while building this lesson, and pins the behaviour that fixed it. Also checks the load-test
golden numbers keep the promises the README makes (no duplicates, fast OTPs).

Author: Animesh Kumar Dubey
"""

import json
import signal
import subprocess
import sys
from contextlib import contextmanager
from pathlib import Path

import pytest

from notifications.campaigns import Campaign, CampaignFanout, TokenBucket
from notifications.http_api import make_server, route_of
from notifications.partitioning import ConsumerGroup, StaleGeneration, stable_hash
from notifications.pipeline import (
    DeliveryPipeline,
    EventLoop,
    PipelineConfig,
    PoolSpec,
    ProviderModel,
    ProviderSpec,
)
from notifications.providers import CLOSED, CircuitBreaker, ProviderRouter, ProviderState
from notifications.receipts import ReceiptTracker
from notifications.service import NotificationService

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
    assert exact["full design"]["duplicates"] == 0 and exact["no dedup keys, retry anywhere"]["duplicates"] > 0
    assert exact["no per-user ordering"]["ordering_violations"] > 0
    assert "sent" in exact["receipts merged last-writer-wins"]["final_status"]
    times = [r["campaign_s"] for r in sim["scaling"]["rows"]]
    assert times == sorted(times, reverse=True)  # more partitions and workers, faster
