"""Unit tests for example 3, the hybrid push/pull strategy.

Author: Animesh Kumar Dubey
"""

import pytest

from newsfeed import FakeClock, FollowGraph, HybridFeed, PostStore, SequentialIds

pytestmark = pytest.mark.unit


@pytest.fixture
def world():
    clock = FakeClock(0)
    store, graph = PostStore(clock, SequentialIds()), FollowGraph()
    for fan in ("f1", "f2", "f3"):
        graph.follow(fan, "star")
    graph.follow("f1", "pal")
    feed = HybridFeed(store, graph, celebrity_threshold=3)

    def publish(author):
        clock.advance(1_000)
        post = store.publish(author, author)
        feed.on_publish(post)
        return post

    return feed, publish, graph


def test_celebrity_posts_are_not_pushed(world):
    feed, publish, _ = world
    assert feed.is_celebrity("star") and not feed.is_celebrity("pal")
    publish("star")
    assert feed.counters.feed_writes == 0
    assert feed.pulled_authors == ["star"]


def test_regular_posts_are_pushed(world):
    feed, publish, _ = world
    publish("pal")
    assert feed.counters.feed_writes == 2  # pal and f1


def test_read_merges_cache_with_pulled_celebrities(world):
    feed, publish, _ = world
    p1 = publish("pal")
    s1 = publish("star")
    p2 = publish("pal")
    assert feed.read("f1", 10) == [p2, s1, p1]
    assert feed.counters.timeline_reads == 1  # only the celebrity is pulled
    assert feed.read("f2", 10) == [s1]


def test_threshold_is_inclusive(world):
    feed, _, graph = world
    graph.unfollow("f3", "star")
    assert not feed.is_celebrity("star")  # 2 followers < 3


def test_follow_of_regular_author_backfills_but_celebrity_does_not(world):
    feed, publish, graph = world
    publish("pal")
    publish("star")
    graph.follow("f2", "pal")
    feed.on_follow("f2", "pal")
    writes = feed.counters.feed_writes
    graph.follow("f4", "star")
    feed.on_follow("f4", "star")
    assert feed.counters.feed_writes == writes  # nothing copied for a pulled author
    assert [p.author for p in feed.read("f4", 10)] == ["star"]
    assert [p.author for p in feed.read("f2", 10)] == ["star", "pal"]


def test_rejects_threshold_below_one():
    with pytest.raises(ValueError):
        HybridFeed(PostStore(FakeClock()), FollowGraph(), celebrity_threshold=0)
