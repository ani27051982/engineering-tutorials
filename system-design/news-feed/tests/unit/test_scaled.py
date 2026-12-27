"""Unit tests for the scaled feed: eventual consistency windows, back-pressure, rebuilds.

Each test names the consistency model it shows. "Before drain" is the
window in which the fan-out task is still queued.

Author: Animesh Kumar Dubey
"""

import pytest

from newsfeed import FakeClock, FollowGraph, PostStore, PullFeed, ScaledFeed, SequentialIds

pytestmark = pytest.mark.unit


def world(**options):
    clock = FakeClock(1_000)
    store, graph = PostStore(clock, SequentialIds()), FollowGraph()
    feed = ScaledFeed(store, graph, clock, **{"celebrity_threshold": 10, "batch_size": 2, **options})
    return clock, store, graph, feed


def follow(graph, feed, a, b):
    graph.follow(a, b)
    feed.on_follow(a, b)


def publish(clock, store, feed, author, text="hi"):
    clock.advance(1_000)
    post = store.publish(author, text)
    feed.on_publish(post)
    return post


def ids(posts):
    return [p.post_id for p in posts]


def test_publish_is_read_your_writes_for_the_author_and_eventual_for_followers():
    clock, store, graph, feed = world()
    for fan in ("bo", "cy", "di"):
        follow(graph, feed, fan, "ana")
    feed.drain()
    post = publish(clock, store, feed, "ana")
    assert ids(feed.read("ana", 10)) == [post.post_id]  # the author sees it at once
    assert feed.read("bo", 10) == [] and feed.queue.depth() == 2  # 3 followers / batch 2: queued
    assert feed.drain() == 2
    assert all(ids(feed.read(f, 10)) == [post.post_id] for f in ("bo", "cy", "di"))


def test_follow_backfill_is_eventual_and_ordered_with_the_authors_pushes():
    clock, store, graph, feed = world()
    old = publish(clock, store, feed, "ana", "old")
    feed.warm("bo")  # bo already has a timeline (an existing user)
    follow(graph, feed, "bo", "ana")  # backfill queued on ana's partition
    new = publish(clock, store, feed, "ana", "new")  # push queued behind it
    assert feed.read("bo", 10) == []  # inside the window: the follow is not visible yet
    feed.drain()
    assert ids(feed.read("bo", 10)) == [new.post_id, old.post_id]


def test_unfollow_is_immediate_for_the_follower():
    clock, store, graph, feed = world()
    follow(graph, feed, "bo", "ana")
    publish(clock, store, feed, "ana")
    feed.drain()
    graph.unfollow("bo", "ana")
    feed.on_unfollow("bo", "ana")
    assert feed.read("bo", 10) == [] and feed.cache.length("bo") == 0


def test_delete_hides_the_post_at_once_and_cleans_caches_eventually():
    clock, store, graph, feed = world()
    for fan in ("bo", "cy"):
        follow(graph, feed, fan, "ana")
    post = publish(clock, store, feed, "ana")
    feed.drain()
    store.delete(post.post_id)
    feed.on_delete(post, graph.followers("ana"))
    assert feed.read("bo", 10) == []  # hydration skips it: strong for deletes
    assert feed.cache.length("bo") == 1  # but the ID is still cached (eventual clean-up)
    feed.drain()
    assert feed.cache.length("bo") == 0 and feed.cache.length("cy") == 0


def test_stale_read_without_the_read_filter_shows_the_eventual_consistency_anomaly():
    """With the edge check on write and the read filter off, an in-flight push
    is still filtered by the edge check; turning *both* off shows the anomaly:
    a post from an account the reader has just unfollowed."""
    clock, store, graph, feed = world(check_edge_on_write=False, filter_on_read=False)
    follow(graph, feed, "bo", "ana")
    feed.drain()
    post = publish(clock, store, feed, "ana")  # push for bo is queued
    graph.unfollow("bo", "ana")
    feed.on_unfollow("bo", "ana")  # cleans bo's timeline now...
    feed.drain()  # ...then the queued push writes the post back
    assert ids(feed.read("bo", 10)) == [post.post_id]  # stale: bo no longer follows ana

    clock, store, graph, feed = world()  # defaults: edge check on write and read filter
    follow(graph, feed, "bo", "ana")
    feed.drain()
    publish(clock, store, feed, "ana")
    graph.unfollow("bo", "ana")
    feed.on_unfollow("bo", "ana")
    feed.drain()
    assert feed.read("bo", 10) == [] and feed.edge_skips == 1


def test_celebrity_posts_are_pulled_and_never_written_to_follower_timelines():
    clock, store, graph, feed = world(celebrity_threshold=2)
    for fan in ("bo", "cy"):
        follow(graph, feed, fan, "star")
    feed.drain()
    post = publish(clock, store, feed, "star")
    assert feed.queue.depth() == 0 and feed.cache.length("bo") == 0
    assert ids(feed.read("bo", 10)) == [post.post_id]  # pulled: fresh with no lag
    assert feed.pulled_authors == ["star"]


def test_full_queue_spills_author_to_pull_and_the_post_is_still_visible():
    clock, store, graph, feed = world(partitions=1, queue_capacity=1, batch_size=1, workers=1)
    for fan in ("bo", "cy"):
        follow(graph, feed, fan, "ana")
    feed.drain()
    post = publish(clock, store, feed, "ana")  # 2 tasks needed, room for 1
    assert feed.spilled_posts == 1 and feed.pulled_authors == ["ana"]
    assert ids(feed.read("cy", 10)) == [post.post_id]  # visible via the pull path at once
    feed.drain()
    assert ids(feed.read("bo", 10)) == [post.post_id]  # pushed and pulled: merged without duplicates


def test_worker_crash_redelivers_and_inserts_stay_idempotent():
    clock, store, graph, feed = world()
    for fan in ("bo", "cy"):
        follow(graph, feed, fan, "ana")
    feed.drain()
    publish(clock, store, feed, "ana")
    duplicates = feed.cache.stats.duplicates
    for w in feed.workers:
        w.crash_after = 0
    feed.drain()
    assert feed.crashes == 1 and feed.queue.stats.redelivered == 1
    # The redelivered task wrote both followers again: two no-op duplicates, still one entry each.
    assert feed.cache.length("bo") == feed.cache.length("cy") == 1
    assert feed.cache.stats.duplicates - duplicates == 2


def test_miss_rebuilds_from_the_store_and_matches_pull():
    clock, store, graph, feed = world(ttl_ms=5_000)
    follow(graph, feed, "bo", "ana")
    follow(graph, feed, "bo", "cy")
    feed.drain()
    posts = [publish(clock, store, feed, a) for a in ("ana", "cy", "ana")]
    feed.drain()
    assert feed.cache.stats.skipped >= 2  # bo has no timeline yet: pushes skipped (inactive)
    assert ids(feed.read("bo", 10)) == ids(PullFeed(store, graph).read("bo", 10)) == ids(posts[::-1])
    assert feed.cache.stats.misses == 1 and feed.cache.has("bo")
    clock.advance(6_000)
    assert not feed.cache.has("bo")  # expired: inactive again


def test_warm_up_rebuilds_before_the_first_read():
    clock, store, graph, feed = world(ttl_ms=5_000)
    follow(graph, feed, "bo", "ana")
    publish(clock, store, feed, "ana")
    feed.drain()
    assert feed.warm("bo") is True and feed.warm("bo") is False
    feed.read("bo", 10)
    assert feed.cache.stats.misses == 0 and feed.cache.stats.hits == 1


def test_rebuild_after_shard_loss_restores_the_feed():
    clock, store, graph, feed = world(shards=2)
    for i in range(20):
        follow(graph, feed, f"u{i}", "ana")
    feed.drain()
    post = publish(clock, store, feed, "ana")
    feed.drain()
    victims = [f"u{i}" for i in range(20) if feed.cache.shard_for(f"u{i}").name == "timeline-1"]
    assert feed.cache.fail_shard("timeline-1") >= len(victims) > 0
    assert all(ids(feed.read(f"u{i}", 10)) == [post.post_id] for i in range(20))
    assert feed.cache.stats.misses == len(victims)  # each lost reader rebuilt once, on a survivor


def test_hot_cache_serves_celebrity_timeline_from_memory_and_can_be_stale():
    clock, store, graph, feed = world(celebrity_threshold=2, hot_cache_ttl_ms=500)
    for fan in ("bo", "cy"):
        follow(graph, feed, fan, "star")
    first = publish(clock, store, feed, "star")
    assert ids(feed.read("bo", 10)) == [first.post_id]
    reads = feed.counters.timeline_reads
    clock.advance(100)
    second = store.publish("star", "again")
    feed.on_publish(second)
    assert ids(feed.read("cy", 10)) == [first.post_id]  # served from memory: stale for up to 500 ms
    assert feed.counters.timeline_reads == reads and feed.hot_stale_reads == 1
    clock.advance(500)
    assert ids(feed.read("cy", 10)) == [second.post_id, first.post_id]


def test_feed_read_that_misses_counts_as_a_miss_and_not_also_as_a_hit():
    clock, store, graph, feed = world(ttl_ms=1_000)
    follow(graph, feed, "bo", "ana")
    publish(clock, store, feed, "ana")
    for _ in range(5):
        clock.advance(5_000)
        feed.read("bo", 10)
    assert (feed.cache.stats.misses, feed.cache.stats.hits) == (5, 0)
    feed.read("bo", 10)
    assert (feed.cache.stats.misses, feed.cache.stats.hits) == (5, 1)


def test_read_past_the_end_of_a_trimmed_timeline_falls_back_to_a_pull():
    clock, store, graph, feed = world(max_len=5)
    follow(graph, feed, "bo", "ana")
    posts = [publish(clock, store, feed, "ana", str(i)) for i in range(20)]
    feed.drain()
    assert ids(feed.read("bo", 5)) == ids(posts[:-6:-1]) and feed.fallback_pulls == 0  # the timeline is enough
    assert ids(feed.read("bo", 12)) == ids(posts[:-13:-1]) and feed.fallback_pulls == 1
    assert ids(feed.read("bo", 5, as_of=posts[9].created_at)) == ids(posts[9:4:-1])


def test_drain_sweeps_timelines_of_users_who_never_come_back():
    clock, store, graph, feed = world(ttl_ms=1_000)
    for i in range(30):
        follow(graph, feed, f"u{i}", "ana")
        feed.warm(f"u{i}")
    clock.advance(5_000)
    feed.drain()
    assert feed.cache.timelines() == 0
