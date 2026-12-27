"""Integration: the scaled fan-out shows the same feeds as push, pull and hybrid once drained,
and the service runs it end to end, including with background workers.

Author: Animesh Kumar Dubey
"""

import random
import time

import pytest

from newsfeed import (
    FakeClock,
    FollowGraph,
    HybridFeed,
    NewsFeedService,
    PostStore,
    PullFeed,
    ScaledFeed,
    SequentialIds,
    scaled_fanout,
)
from newsfeed.workload import Workload, run

pytestmark = pytest.mark.integration

SMALL = Workload(users=120, celebrities=3, posts=300, reads=400, seed=11)


def test_scaled_feed_converges_to_the_same_feeds_as_every_other_strategy():
    digests = {name: run(name, SMALL, threshold=30)["feeds_digest"] for name in ("push", "pull", "hybrid", "scaled")}
    assert len(set(digests.values())) == 1, digests


def test_service_with_scaled_fanout_follow_post_like_delete_and_page():
    clock = FakeClock(1_700_000_000_000)
    svc = NewsFeedService(clock, fanout_factory=scaled_fanout(celebrity_threshold=3, shards=4, batch_size=2))
    for fan in ("bo", "cy", "di"):
        svc.follow(fan, "star")
    svc.follow("bo", "pal")
    pal = svc.publish("pal", "from a friend")
    clock.advance(60_000)
    star = svc.publish("star", "from a star")
    svc.like("bo", pal.post_id)
    page = svc.feed("bo", limit=1)
    assert [i.post.text for i in page.items] == ["from a friend"]
    page2 = svc.feed("bo", limit=1, cursor=page.next_cursor)
    assert [i.post.post_id for i in page2.items] == [star.post_id]
    svc.delete_post(star.post_id, "star")
    assert [i.post.author for i in svc.feed("cy").items] == []
    stats = svc.stats()
    assert stats["fanout"] == "scaled" and stats["pulled_authors"] == ["star"] and stats["queue_depth"] == 0
    with pytest.raises(PermissionError):
        svc.delete_post(pal.post_id, "bo")


def test_background_workers_make_followers_consistent_eventually():
    svc = NewsFeedService(fanout_factory=scaled_fanout(celebrity_threshold=100, batch_size=5), auto_drain=False)
    for i in range(30):
        svc.follow(f"f{i}", "ana")
    svc.drain()
    post = svc.publish("ana", "hello")
    assert [p.post_id for p in svc.fanout.read("ana", 5)] == [post.post_id]  # read-your-writes
    assert svc.stats()["queue_depth"] == 6  # 30 followers in batches of 5, not yet applied
    svc.start_workers(interval_s=0.001)
    try:
        deadline = time.monotonic() + 10
        while svc.stats()["queue_depth"] and time.monotonic() < deadline:
            time.sleep(0.005)
    finally:
        svc.stop_workers()
    pull = PullFeed(svc.store, svc.graph)
    with svc._lock:
        assert all(svc.fanout.read(f"f{i}", 5) == pull.read(f"f{i}", 5) == [post] for i in range(30))


@pytest.mark.parametrize("seed", range(40))
def test_random_history_shows_what_pull_shows_even_with_tiny_timelines(seed):
    """Follows, unfollows, posts, deletes, lost shards and idle time in random order,
    with timelines of only 2 to 9 posts: once drained, every read equals the pull."""
    rng = random.Random(seed)
    clock = FakeClock(1_000)
    store, graph = PostStore(clock, SequentialIds()), FollowGraph()
    size, threshold = rng.choice([2, 4, 9]), rng.choice([1, 2, 4, 99])
    scaled = ScaledFeed(store, graph, clock, celebrity_threshold=threshold, max_len=size, shards=2, partitions=2,
                        ttl_ms=rng.choice([None, 30, 300]), queue_capacity=rng.choice([2, 1_000]), batch_size=2)
    feeds = [HybridFeed(store, graph, threshold, size), scaled]
    pull = PullFeed(store, graph)
    users, posts = [f"u{i}" for i in range(7)], []
    for step in range(120):
        clock.advance(rng.choice([0, 1, 7]))
        a, b = rng.sample(users, 2)
        kind = rng.choice(["post", "post", "post", "follow", "unfollow", "delete", "shard", "read", "read"])
        if kind == "post":
            posts.append(store.publish(a, "x"))
            for feed in feeds:
                feed.on_publish(posts[-1])
        elif kind == "follow" and graph.follow(a, b):
            for feed in feeds:
                feed.on_follow(a, b)
        elif kind == "unfollow" and graph.unfollow(a, b):
            for feed in feeds:
                feed.on_unfollow(a, b)
        elif kind == "delete" and posts:
            post = store.delete(posts.pop(rng.randrange(len(posts))).post_id)
            for feed in feeds:
                feed.on_delete(post, graph.followers(post.author))
        elif kind == "shard" and rng.random() < 0.3:
            scaled.cache.fail_shard(rng.choice(list(scaled.cache.shards)))
            scaled.cache.add_shard(f"replacement-{step}")
        elif kind == "read":
            scaled.drain()
            limit, as_of = rng.choice([1, 3, 8]), rng.choice([None, clock.now_ms() - rng.randrange(40)])
            expected = pull.read(a, limit, as_of)
            assert [feed.read(a, limit, as_of) for feed in feeds] == [expected, expected], (step, a, limit, as_of)
