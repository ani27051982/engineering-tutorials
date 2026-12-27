"""Unit tests for the ranking pipeline: feature deadline, fallback, circuit breaker, seen filter.

Author: Animesh Kumar Dubey
"""

import pytest

from newsfeed import (
    AffinityStore,
    CircuitBreaker,
    Cursor,
    FakeClock,
    FeatureStore,
    FeedRanker,
    NewsFeedService,
    Post,
    RankingPipeline,
    SeenStore,
)

pytestmark = pytest.mark.unit

MIN = 60_000
AS_OF = 100 * MIN


def posts():
    # The friend's post is older, but bo likes the friend: with features it ranks first.
    return [Post(1, "friend", "t", AS_OF - 30 * MIN), Post(2, "news", "t", AS_OF - 1 * MIN)]


def pipeline(latency=0.0, timeout=30.0, error_rate=0.0, breaker=None):
    affinity = AffinityStore()
    affinity.record("bo", "friend", 3)
    ranker = FeedRanker(affinity)
    store = FeatureStore(affinity, lambda: latency if not callable(latency) else latency(), error_rate)
    return RankingPipeline(ranker, store, timeout, breaker)


def order(result):
    return [r.post.post_id for r in result.ranked]


def test_fast_feature_store_gives_the_full_ranking():
    result = pipeline(latency=5.0).rank("bo", posts(), AS_OF)
    assert order(result) == [1, 2] and not result.recency_only and result.latency_ms == 5.0


def test_slow_feature_store_times_out_and_falls_back_to_recency():
    result = pipeline(latency=200.0, timeout=30.0).rank("bo", posts(), AS_OF)
    assert result.recency_only and result.reason == "timeout"
    assert order(result) == [2, 1]  # newest first: affinity unknown
    assert result.latency_ms == 30.0  # the read waited the timeout, not 200 ms


def test_without_timeout_the_read_waits_for_the_slow_store():
    result = pipeline(latency=200.0, timeout=None).rank("bo", posts(), AS_OF)
    assert not result.recency_only and result.latency_ms == 200.0


def test_feature_store_error_falls_back():
    p = pipeline(error_rate=1.0)
    result = p.rank("bo", posts(), AS_OF)
    assert result.reason == "error" and order(result) == [2, 1] and p.fallbacks == {"error": 1}


def test_breaker_opens_after_consecutive_timeouts_and_recovers_half_open():
    clock = FakeClock()
    breaker = CircuitBreaker(clock, failures=3, cooldown_ms=1_000)
    latency = [200.0]
    p = pipeline(latency=lambda: latency[0], breaker=breaker)
    for _ in range(3):
        assert p.rank("bo", posts(), AS_OF).reason == "timeout"
    assert breaker.state == "open" and breaker.opens == 1
    calls = p.features.calls
    result = p.rank("bo", posts(), AS_OF)
    assert result.reason == "breaker_open" and result.latency_ms == 0.0  # fail fast, no 30 ms wait
    assert p.features.calls == calls
    clock.advance(1_000)
    assert breaker.state == "half_open"
    latency[0] = 5.0  # the store is back
    assert not p.rank("bo", posts(), AS_OF).recency_only
    assert breaker.state == "closed"


def test_seen_store_is_bounded_and_keeps_the_first_impression():
    seen = SeenStore(max_per_user=2)
    seen.mark("bo", [1, 2], 10)
    seen.mark("bo", [2, 3], 20)
    assert seen.seen_at("bo", 1) is None  # evicted (oldest)
    assert seen.seen_at("bo", 2) == 10 and seen.seen_at("bo", 3) == 20


def test_hide_seen_drops_posts_shown_before_as_of():
    p = pipeline()
    p.seen.mark("bo", [2], AS_OF - 5)
    result = p.rank("bo", posts(), AS_OF, hide_seen=True)
    assert order(result) == [1] and result.seen_filtered == 1
    assert order(p.rank("bo", posts(), AS_OF)) == [1, 2]  # without hide_seen nothing is dropped


def test_service_marks_served_items_seen_and_hides_them_on_the_next_fresh_read():
    clock = FakeClock(10 * MIN)
    svc = NewsFeedService(clock)
    svc.follow("bo", "ana")
    for i in range(3):
        clock.advance(MIN)
        svc.publish("ana", f"p{i}")
    first = svc.feed("bo", limit=2)
    clock.advance(MIN)
    fresh = svc.feed("bo", limit=2, hide_seen=True)
    assert [i.post.text for i in first.items] == ["p2", "p1"]
    assert [i.post.text for i in fresh.items] == ["p0"]


def test_cursor_round_trips_the_recency_flag_and_old_cursors_still_decode():
    c = Cursor(5, 7, 9, recency_only=True)
    assert Cursor.decode(c.encode()) == c
    plain = Cursor(5, 7, 9)
    assert Cursor.decode(plain.encode()) == plain and not plain.recency_only
    with pytest.raises(ValueError):
        Cursor.decode(Cursor(5, 7, 9).encode()[:-1] + "x")


def test_half_open_breaker_lets_one_trial_through_until_it_reports():
    clock = FakeClock()
    breaker = CircuitBreaker(clock, failures=1, cooldown_ms=100)
    breaker.record(False)
    clock.advance(100)
    assert [breaker.allow() for _ in range(4)] == [True, False, False, False]
    assert breaker.short_circuited == 3
    breaker.record(True)
    assert breaker.state == "closed" and breaker.allow() and breaker.allow()


def test_half_open_trial_that_never_reports_is_replaced_after_a_cooldown():
    clock = FakeClock()
    breaker = CircuitBreaker(clock, failures=1, cooldown_ms=100)
    breaker.record(False)
    clock.advance(100)
    assert breaker.allow()  # this caller dies and never calls record()
    clock.advance(99)
    assert not breaker.allow()
    clock.advance(1)
    assert breaker.allow() and not breaker.allow()
