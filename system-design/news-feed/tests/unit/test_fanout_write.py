"""Unit tests for example 1, fan-out on write (push).

Author: Animesh Kumar Dubey
"""

import pytest

from newsfeed import FakeClock, FollowGraph, PostStore, PushFeed, SequentialIds

pytestmark = pytest.mark.unit


@pytest.fixture
def world():
    clock = FakeClock(0)
    store, graph = PostStore(clock, SequentialIds()), FollowGraph()
    return clock, store, graph


def publish(clock, store, feed, author, text):
    clock.advance(1_000)
    post = store.publish(author, text)
    feed.on_publish(post)
    return post


def test_publish_writes_one_entry_per_follower_plus_author(world):
    clock, store, graph = world
    for f in ("bo", "cy", "di"):
        graph.follow(f, "ana")
    feed = PushFeed(store, graph)
    post = publish(clock, store, feed, "ana", "hi")
    assert feed.counters.feed_writes == 4
    for user in ("ana", "bo", "cy", "di"):
        assert feed.read(user, 10) == [post]
    assert feed.counters.cache_reads == 4
    assert feed.counters.timeline_reads == 0


def test_read_is_newest_first_and_respects_as_of(world):
    clock, store, graph = world
    graph.follow("bo", "ana")
    graph.follow("bo", "cy")
    feed = PushFeed(store, graph)
    p1 = publish(clock, store, feed, "ana", "1")
    p2 = publish(clock, store, feed, "cy", "2")
    p3 = publish(clock, store, feed, "ana", "3")
    assert feed.read("bo", 10) == [p3, p2, p1]
    assert feed.read("bo", 2) == [p3, p2]
    assert feed.read("bo", 10, as_of=p2.created_at) == [p2, p1]


def test_cache_is_bounded_and_drops_oldest(world):
    clock, store, graph = world
    feed = PushFeed(store, graph, cache_size=3)
    posts = [publish(clock, store, feed, "ana", str(i)) for i in range(5)]
    assert feed.cache.length("ana") == 3
    assert feed.read("ana", 10) == posts[:1:-1]


def test_follow_backfills_and_unfollow_removes(world):
    clock, store, graph = world
    feed = PushFeed(store, graph)
    old = publish(clock, store, feed, "ana", "before you followed")
    graph.follow("bo", "ana")
    feed.on_follow("bo", "ana")
    assert feed.read("bo", 10) == [old]
    graph.unfollow("bo", "ana")
    feed.on_unfollow("bo", "ana")
    assert feed.read("bo", 10) == []


def test_rejects_empty_cache(world):
    _, store, graph = world
    with pytest.raises(ValueError):
        PushFeed(store, graph, cache_size=0)
