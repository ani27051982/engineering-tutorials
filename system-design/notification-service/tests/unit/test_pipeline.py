"""Unit tests for the delivery pipeline on a virtual clock: lanes, breakers, 429s, crashes, ordering.

Every scenario is small and seeded, so it runs in milliseconds and gives the same numbers each time.

Author: Animesh Kumar Dubey
"""

import pytest

from notifications.campaigns import Campaign
from notifications.pipeline import (
    DeliveryPipeline,
    EventLoop,
    PipelineConfig,
    PoolSpec,
    ProviderModel,
    ProviderSpec,
)

pytestmark = pytest.mark.unit


def build(cfg, models, pool=PoolSpec(("sms",), partitions=4, workers=1, slots=8), channel="sms"):
    loop = EventLoop()
    specs = [ProviderSpec(m, w, max_in_flight=8) for m, w in models]
    return loop, DeliveryPipeline(loop, cfg, {"p": pool}, {channel: specs})


def otp_p99_during_campaign(lanes):
    cfg = PipelineConfig("t", lanes=lanes, campaign_rate=None, bulk_backlog=None, scan_rate=1_000_000)
    push = ProviderModel("push-a", 30, per_recipient_ms=0.3, jitter_ms=5)
    loop, pipe = build(cfg, [(push, 1)], PoolSpec(("push",), partitions=4, workers=1, slots=8), "push")
    pipe.start_campaign(Campaign("sale", 50_000, 500, "push"), at=0)
    for i in range(20):
        loop.at(100 + i * 50, pipe.submit, "otp", "push", f"user{i}")
    loop.run()
    return pipe.latency["otp"].quantile(0.99), pipe


def test_priority_lanes_keep_otps_fast_while_a_campaign_floods_the_channel():
    fast, pipe = otp_p99_during_campaign(lanes=True)
    slow, _ = otp_p99_during_campaign(lanes=False)
    assert fast < 150  # about one provider call
    assert slow > 1_000  # stuck behind campaign batches in the one FIFO
    assert pipe.campaign["finished_at"] is not None and pipe.duplicates() == 0


def test_breaker_moves_traffic_to_the_healthy_provider_during_an_outage():
    results = {}
    for breakers in (True, False):
        cfg = PipelineConfig("t", breakers=breakers)
        a = ProviderModel("sms-a", 80, jitter_ms=10, outages=((0, 60_000, "connect_timeout"),))
        b = ProviderModel("sms-b", 120, jitter_ms=10)
        loop, pipe = build(cfg, [(a, 3), (b, 1)])
        for i in range(400):
            loop.at(i * 25, pipe.submit, "otp", "sms", f"user{i}")
        loop.run()
        results[breakers] = pipe
        assert pipe.counts["done"] == 400 and pipe.counts["dead_lettered"] == 0
    with_b, without = results[True], results[False]
    # Without a breaker every OTP that picks sms-a first waits out a 500 ms connect timeout.
    assert sum(with_b.calls["sms-a"].values()) < sum(without.calls["sms-a"].values()) / 3
    assert with_b.latency["otp"].quantile(0.5) < 200 < 500 < without.latency["otp"].quantile(0.5)
    assert with_b.latency["otp"].quantile(0.99) < without.latency["otp"].quantile(0.99)


def test_retry_after_is_honoured_instead_of_hammering_the_provider():
    cfg = PipelineConfig("t")
    slow_lane = ProviderModel("sms-a", 20, jitter_ms=1, rate_per_s=10)
    loop, pipe = build(cfg, [(slow_lane, 1)])
    for i in range(40):
        pipe.submit("otp", "sms", f"user{i}")
    loop.run()
    assert pipe.counts["done"] == 40 and pipe.counts["dead_lettered"] == 0
    # 40 sends at 10/s need about 3 extra seconds; the router waits out each Retry-After,
    # so only the calls already in flight when the first 429 came back are throttled.
    assert loop.now >= 3_000
    assert pipe.counts["throttled"] <= 8 * 4
    assert slow_lane.calls < 40 + 8 * 4


def crash_run(dedup_keys):
    cfg = PipelineConfig("t", crash_rate=0.3, dedup_keys=dedup_keys, visibility_timeout_ms=1_000)
    loop, pipe = build(cfg, [(ProviderModel("sms-a", 50, jitter_ms=5), 1)])
    for i in range(200):
        loop.at(i * 5, lambda i=i: pipe.submit("otp", "sms", f"user{i}", dedup_key=f"otp{i}:sms"))
    loop.run()
    return pipe


def test_worker_crash_after_send_does_not_duplicate_with_dedup_keys():
    safe, unsafe = crash_run(True), crash_run(False)
    assert safe.counts["crashes"] > 30 and unsafe.counts["crashes"] > 30
    assert safe.duplicates() == 0 and safe.counts["done"] == 200
    assert unsafe.duplicates() > 30  # each redelivery is a new key, so a new SMS
    assert safe.counts["reconciled"] > 0  # many finished from the receipt, without another call


def test_ambiguous_timeouts_are_reconciled_not_blindly_resent():
    cfg = PipelineConfig("t")
    a = ProviderModel("sms-a", 50, jitter_ms=5, ambiguous_rate=0.3, read_timeout_ms=1_000, seed=3)
    b = ProviderModel("sms-b", 50, jitter_ms=5, seed=4)
    loop, pipe = build(cfg, [(a, 1), (b, 1)])
    for i in range(300):
        loop.at(i * 5, lambda i=i: pipe.submit("otp", "sms", f"user{i}", dedup_key=f"otp{i}:sms"))
    loop.run()
    assert pipe.counts["done"] == 300 and pipe.duplicates() == 0
    assert pipe.counts["reconciled"] > 0


def ordering_run(ordered):
    cfg = PipelineConfig("t", ordered=ordered)
    flaky = ProviderModel("push-a", 30, jitter_ms=30, error_rate=0.2, seed=5)
    loop, pipe = build(cfg, [(flaky, 1)], PoolSpec(("push",), 4, 1, 8), "push")
    for seq in range(100):
        loop.at(seq * 2, lambda s=seq: pipe.submit("order", "push", "hot-user", seq=s, dedup_key=f"o{s}:push"))
    loop.at(100, pipe.submit, "otp", "push", "someone-else")
    loop.run()
    return pipe


def test_per_user_ordering_holds_through_retries_and_a_hot_user_blocks_only_itself():
    ordered, unordered = ordering_run(True), ordering_run(False)
    assert ordered.counts["ordering_violations"] == 0
    assert unordered.counts["ordering_violations"] > 0  # retried messages overtaken by later ones
    # The hot user's 100 messages run one at a time; another user's OTP is not stuck behind them.
    assert ordered.latency["otp"].quantile(0.99) < 200


def test_campaign_completes_with_stable_batch_keys_and_no_duplicates():
    cfg = PipelineConfig("t", campaign_rate=50_000, crash_rate=0.05, visibility_timeout_ms=500)
    push = ProviderModel("push-a", 30, per_recipient_ms=0.1, jitter_ms=5)
    loop, pipe = build(cfg, [(push, 1)], PoolSpec(("push",), 8, 2, 16), "push")
    pipe.start_campaign(Campaign("sale", 100_000, 500, "push"), at=0)
    loop.run()
    c = pipe.campaign
    assert c["batches_done"] == 200 and c["batches_failed"] == 0
    assert pipe.counts["crashes"] > 0 and pipe.duplicates() == 0
    assert set(pipe.inbox) == {f"sale:{i}" for i in range(200)}
    # The throttle charges 500 tokens a batch at 50,000 per second: 200 batches take at least
    # about two seconds. Crashed batches come back after the 500 ms visibility timeout, adding a tail.
    assert 1_980 <= c["finished_at"] - c["started_at"] < 6_000
