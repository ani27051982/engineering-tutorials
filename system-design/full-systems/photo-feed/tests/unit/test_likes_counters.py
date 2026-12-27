"""Unit: like intents, sharded counters, aggregation, read your own like and drift repair.

Author: Animesh Kumar Dubey
"""

import pytest

from photofeed.clock import FakeClock
from photofeed.counters import LikeStore, ShardedCounters, approx_display
from photofeed.service import ApiError
from tests.helpers import make_service, publish, users

pytestmark = pytest.mark.unit


@pytest.mark.parametrize("n,want", [(0, "0"), (999, "999"), (1_000, "1K"), (1_234, "1.2K"), (1_299, "1.2K"),
                                    (12_345, "12K"), (999_999, "999K"), (1_250_000, "1.2M"),
                                    (3_000_000_000, "3B")])
def test_approx_display_rounds_down(n, want):
    assert approx_display(n) == want


def test_like_store_versions_reject_reordered_intents():
    s = LikeStore()
    assert s.apply(1, 7, True, 1) == "changed"
    assert s.apply(1, 7, True, 2) == "unchanged"  # a double tap
    assert s.apply(1, 7, False, 4) == "changed"
    assert s.apply(1, 7, True, 3) == "stale"  # the older like arrived late
    assert not s.liked(1, 7) and s.count(1) == 0 and s.version(1, 7) == 4


def test_unversioned_store_lets_the_last_arrival_win():
    s = LikeStore(versioned=False)
    s.apply(1, 7, True, 1)
    s.apply(1, 7, False, 4)
    s.apply(1, 7, True, 3)
    assert s.liked(1, 7)


def test_counter_splits_when_hot_and_the_sum_is_unchanged():
    clock = FakeClock(0)
    c = ShardedCounters(clock, hot_shards=16, hot_rate_per_s=50)
    for u in range(50):
        c.incr(9, u, 1)
    assert c.shard_count(9) == 1
    rows = {c.incr(9, u, 1) for u in range(50, 400)}
    assert c.shard_count(9) == 16 and len(rows) == 16 and c.exact(9) == 400 and 9 in c.hot_posts


def test_cached_count_lags_until_aggregation_except_for_your_own_like():
    clock = FakeClock(0)
    c = ShardedCounters(clock, aggregate_interval_ms=5_000)
    c.incr(9, 1, 1)
    c.incr(9, 2, 1)
    assert (c.cached(9), c.cached(9, viewer=1)) == (0, 1)
    assert not c.due()
    clock.advance(5_000)
    assert c.due() and c.aggregate() == {"posts": 1, "rows_read": 1}
    assert c.cached(9, viewer=1) == 2  # the pending delta is folded in, not counted twice


def test_single_row_baseline_never_splits():
    c = ShardedCounters(FakeClock(0), enabled=False)
    for u in range(500):
        c.incr(9, u, 1)
    assert c.shard_count(9) == 1


def test_service_like_unlike_and_counts():
    svc, clock = make_service()
    ann, ben, cat = users(svc, "ann", "ben", "cat")
    for u in (ben, cat):
        svc.follow(u, ann)
    pid = publish(svc, clock, ann, "p")
    assert svc.like(ben, pid)["like_count"] == 1  # ben sees their own like at once
    assert svc.get_post(cat, pid)["like_count"] == 0  # cat sees the aggregated count
    assert svc.like(ben, pid)["result"] == "unchanged"
    svc.aggregate_counters()
    assert svc.get_post(cat, pid)["like_count"] == 1
    svc.like(ben, pid, liked=False)
    svc.aggregate_counters()
    assert svc.get_post(cat, pid)["like_count"] == 0 and not svc.get_post(ben, pid)["liked_by_viewer"]


def test_explicit_sequence_numbers_order_intents():
    svc, clock = make_service()
    ann, ben = users(svc, "ann", "ben")
    svc.follow(ben, ann)
    pid = publish(svc, clock, ann, "p")
    svc.like(ben, pid, True, seq=1)
    svc.like(ben, pid, False, seq=3)
    assert svc.like(ben, pid, True, seq=2)["result"] == "stale"
    svc.aggregate_counters()
    assert svc.get_post(ann, pid)["like_count"] == 0


def test_reconcile_repairs_lost_counter_writes():
    svc, clock = make_service()
    ann, *fans = users(svc, "ann", *[f"f{i}" for i in range(5)])
    for f in fans:
        svc.follow(f, ann)
    pid = publish(svc, clock, ann, "p")
    svc.faults["lose_counter_writes"]["remaining"] = 2
    for f in fans:
        svc.like(f, pid)
    svc.aggregate_counters()
    assert svc.get_post(ann, pid)["like_count"] == 3
    assert svc.reconcile_counters() == {"posts_fixed": 1}
    assert svc.get_post(ann, pid)["like_count"] == 5


def test_the_background_loop_recounts_every_ten_minutes():
    svc, clock = make_service()
    ann, ben = users(svc, "ann", "ben")
    pid = publish(svc, clock, ann, "p")
    svc.faults["lose_counter_writes"]["remaining"] = 1
    svc.like(ben, pid)
    clock.advance(svc.cfg.reconcile_interval_ms - 1_000)
    svc.tick()
    assert svc.get_post(ann, pid)["like_count"] == 0  # aggregated, still wrong
    clock.advance(1_000)
    assert svc.tick()["reconciled"] == {"posts_fixed": 1}
    assert svc.get_post(ann, pid)["like_count"] == 1
    assert "reconciled" not in svc.tick()  # not on every round


def test_cannot_like_or_comment_what_you_cannot_see():
    svc, clock = make_service()
    ann, bob = users(svc, "ann", "bob", private=("ann",))
    pid = publish(svc, clock, ann, "p")
    for call in (lambda: svc.like(bob, pid), lambda: svc.comment(bob, pid, "hi"), lambda: svc.comments(bob, pid)):
        with pytest.raises(ApiError) as e:
            call()
        assert e.value.status == 404


def test_comments_from_blocked_users_are_hidden():
    svc, clock = make_service()
    ann, bob, cat = users(svc, "ann", "bob", "cat")
    pid = publish(svc, clock, ann, "p")
    svc.comment(bob, pid, "from bob")
    svc.comment(cat, pid, "from cat")
    svc.block(cat, bob)
    assert [c["text"] for c in svc.comments(cat, pid)] == ["from cat"]
    assert len(svc.comments(ann, pid)) == 2 and svc.get_post(ann, pid)["comment_count"] == 2
    with pytest.raises(ApiError):
        svc.comment(bob, pid, "")
