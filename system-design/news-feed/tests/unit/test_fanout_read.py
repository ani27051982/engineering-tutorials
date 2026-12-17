"""Unit tests for example 2, fan-out on read (pull) and the k-way merge.

Author: Animesh Kumar Dubey
"""

import pytest

from newsfeed import FakeClock, FollowGraph, Post, PostStore, PullFeed, SequentialIds, merge_newest

pytestmark = pytest.mark.unit


def test_publish_costs_nothing_and_read_merges_every_followee():
    clock = FakeClock(0)
    store, graph = PostStore(clock, SequentialIds()), FollowGraph()
    for followee in ("ana", "cy", "di"):
        graph.follow("bo", followee)
    feed = PullFeed(store, graph)
    posts = []
    for author in ("ana", "cy", "bo", "di", "ana"):
        clock.advance(1_000)
        posts.append(store.publish(author, author))
        feed.on_publish(posts[-1])
    assert feed.counters.feed_writes == 0
    assert feed.read("bo", 10) == posts[::-1]
    # One timeline per followee plus the reader's own.
    assert feed.counters.timeline_reads == 4
    assert feed.counters.posts_scanned == 5


def test_each_timeline_contributes_at_most_limit_posts():
    clock = FakeClock(0)
    store, graph = PostStore(clock, SequentialIds()), FollowGraph()
    graph.follow("bo", "ana")
    feed = PullFeed(store, graph)
    for i in range(30):
        clock.advance(1)
        store.publish("ana", str(i))
    assert [p.text for p in feed.read("bo", 3)] == ["29", "28", "27"]
    assert feed.counters.posts_scanned == 3


def test_merge_newest_drops_duplicates_and_stops_at_limit():
    a = [Post(5, "x", "t", 50), Post(3, "x", "t", 30)]
    b = [Post(5, "x", "t", 50), Post(4, "y", "t", 40), Post(1, "y", "t", 10)]
    assert [p.post_id for p in merge_newest([a, b], 10)] == [5, 4, 3, 1]
    assert [p.post_id for p in merge_newest([a, b], 2)] == [5, 4]
    assert merge_newest([], 3) == []


def test_merge_orders_same_millisecond_posts_by_id():
    a = [Post(7, "x", "t", 100)]
    b = [Post(9, "y", "t", 100), Post(8, "y", "t", 100)]
    assert [p.post_id for p in merge_newest([a, b], 5)] == [9, 8, 7]
