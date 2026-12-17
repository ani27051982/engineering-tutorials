"""Unit tests for delivery receipts, provider dedup, campaign fan-out and send-rate control.

Author: Animesh Kumar Dubey
"""

import itertools

import pytest

from notifications.campaigns import AimdRate, Campaign, CampaignFanout, TokenBucket
from notifications.receipts import ProviderDedup, ReceiptTracker, dedup_key

pytestmark = pytest.mark.unit

CALLBACKS = [("sent", 100.0, "cb-sent"), ("delivered", 900.0, "cb-del"), ("sent", 100.0, "cb-sent"),
             ("delivered", 900.0, "cb-del")]


def test_any_order_and_any_repeats_converge_to_delivered():
    finals = set()
    for order in itertools.permutations(CALLBACKS):
        t = ReceiptTracker()
        t.register_send("n1:sms", "sms", "SM1", 0)
        for status, at, cb in order:
            t.on_callback("sms", "SM1", status, at, cb)
        finals.add(t.status("n1:sms"))
        assert t.counts["duplicate"] == 2
    assert finals == {"delivered"}


def test_late_sent_is_stale_with_max_merge_and_wins_with_last_writer():
    for merge, expected in (("max", "delivered"), ("last", "sent")):
        t = ReceiptTracker(merge)
        t.register_send("n1:sms", "sms", "SM1", 0)
        t.on_callback("sms", "SM1", "delivered", 900, "a")
        result = t.on_callback("sms", "SM1", "sent", 100, "b")
        assert t.status("n1:sms") == expected
        assert result == ("stale" if merge == "max" else "applied")


def test_callback_before_the_send_record_is_parked_then_applied():
    t = ReceiptTracker()
    assert t.on_callback("sms", "SM9", "delivered", 500, "x") == "parked"
    assert t.status("n9:sms") is None
    t.register_send("n9:sms", "sms", "SM9", 400)
    assert t.status("n9:sms") == "delivered" and t.reached_user("n9:sms")


def test_callback_carrying_our_dedup_key_registers_an_unrecorded_send():
    t = ReceiptTracker()
    t.on_callback("sms", "SM5", "sent", 200, "y", key="n5:sms")
    assert t.status("n5:sms") == "sent" and t.reached_user("n5:sms")
    assert t.by_status() == {"sent": 1} and len(t) == 1


def test_unknown_status_is_rejected_and_dedup_key_format():
    with pytest.raises(ValueError):
        ReceiptTracker().on_callback("sms", "SM1", "teleported", 0)
    with pytest.raises(ValueError):
        ReceiptTracker("random")
    assert dedup_key("n7", "push") == "n7:push"


def test_provider_dedup_returns_the_first_id_within_the_window():
    d = ProviderDedup(ttl_ms=1_000)
    assert d.check("k", 0) is None
    d.remember("k", "m1", 0)
    assert d.check("k", 999) == "m1" and d.hits == 1
    assert d.check("k", 1_000) is None  # expired


def test_fanout_batches_cover_the_audience_minus_opt_outs():
    c = Campaign("sale", audience=1_234, batch_size=500, opt_out_every=50)
    f = CampaignFanout(c)
    batches = []
    while (b := f.next_batch()) is not None:
        batches.append(b)
    assert [(b.first, b.end) for b in batches] == [(0, 500), (500, 1_000), (1_000, 1_234)]
    opted_out = sum(1 for u in range(1_234) if u % 50 == 0)
    assert sum(b.recipients for b in batches) == 1_234 - opted_out == 1_234 - f.opted_out
    assert c.batches == 3 and f.done()


def test_resuming_from_the_checkpoint_replays_the_same_batch_keys():
    c = Campaign("sale", audience=5_000, batch_size=1_000)
    first = CampaignFanout(c)
    keys = []
    for _ in range(3):
        keys.append(first.next_batch().dedup_key)
        first.commit()
    first.next_batch()  # emitted, but the worker crashes before commit()
    resumed = CampaignFanout(c, checkpoint=first.checkpoint)
    assert resumed.next_batch().dedup_key == "sale:3"  # the same key as the lost one
    assert keys == ["sale:0", "sale:1", "sale:2"]


def test_token_bucket_paces_batches():
    bucket = TokenBucket(rate_per_s=1_000, burst=500, now=0)
    assert bucket.take(500, 0)
    assert not bucket.take(500, 0) and bucket.wait_ms(500, 0) == 500
    assert bucket.take(500, 500)
    bucket.set_rate(2_000, 500)
    assert bucket.wait_ms(500, 500) == 250


def test_aimd_halves_on_429_once_per_hold_and_grows_back():
    rate = AimdRate(target=20_000, floor=2_000, increase_per_s=2_000, hold_ms=1_000)
    rate.tick(0)
    assert rate.on_throttled(100) == 10_000
    assert rate.on_throttled(500) == 10_000  # the same congestion event
    assert rate.on_throttled(1_200) == 5_000 and rate.cuts == 2
    rate.tick(1_500)  # still inside the hold
    assert rate.rate == 5_000
    rate.tick(3_200)
    assert rate.rate == 5_000 + 2_000 * 1.7
    for t in range(4_000, 20_000, 1_000):
        rate.tick(t)
    assert rate.rate == 20_000
