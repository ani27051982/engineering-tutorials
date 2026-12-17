"""Named regressions for the scaled feed: each test guards one bug that is easy to reintroduce.

The test name says which bug. Read the docstring before "fixing" a failure.

Author: Animesh Kumar Dubey
"""

import urllib.request

import pytest

from newsfeed import (
    AffinityStore,
    CircuitBreaker,
    FakeClock,
    FeatureStore,
    FeedRanker,
    FollowGraph,
    NewsFeedService,
    PostStore,
    RankingPipeline,
    ScaledFeed,
    SequentialIds,
    ShardedTimelineCache,
    scaled_fanout,
)
from newsfeed.http_api import make_server, serve_in_background

pytestmark = pytest.mark.regression

MIN = 60_000


def world(**options):
    clock = FakeClock(1_000)
    store, graph = PostStore(clock, SequentialIds()), FollowGraph()
    return clock, store, graph, ScaledFeed(store, graph, clock, **{"celebrity_threshold": 50, **options})


def test_fanout_after_cache_node_loss_does_not_create_a_partial_timeline():
    """Bug: fan-out created a timeline when the user had none. After a cache node
    was lost, the next push made a timeline holding only that one post; reads
    then *hit* and the user's older posts were gone until the timeline aged out.
    Fan-out must only write existing timelines; a missing one is rebuilt on read."""
    clock, store, graph, feed = world(shards=1)
    graph.follow("bo", "ana")
    feed.on_follow("bo", "ana")
    old = []
    for _ in range(3):
        clock.advance(1)
        old.append(store.publish("ana", "old"))
        feed.on_publish(old[-1])
    feed.drain()
    feed.cache.fail_shard("timeline-0")
    feed.cache.add_shard("timeline-new")  # replacement node, empty
    clock.advance(1)
    new = store.publish("ana", "new")
    feed.on_publish(new)
    feed.drain()
    assert [p.post_id for p in feed.read("bo", 10)] == [new.post_id] + [p.post_id for p in reversed(old)]


def test_queued_push_does_not_readd_a_post_after_unfollow():
    """Bug: unfollow cleaned the follower's timeline, then a fan-out task that was
    already queued wrote the unfollowed author's post back. The worker must
    re-check the follow edge when it applies the task."""
    clock, store, graph, feed = world(filter_on_read=False)
    graph.follow("bo", "ana")
    feed.on_follow("bo", "ana")
    feed.drain()
    clock.advance(1)
    feed.on_publish(store.publish("ana", "x"))
    graph.unfollow("bo", "ana")
    feed.on_unfollow("bo", "ana")
    feed.drain()
    assert feed.cache.length("bo") == 0 and feed.read("bo", 10) == []


def test_redelivered_fanout_task_does_not_duplicate_posts():
    """Bug: timeline writes were appends. A worker that crashed after writing but
    before acknowledging got its task redelivered, and followers saw the post twice."""
    clock, store, graph, feed = world()
    graph.follow("bo", "ana")
    feed.on_follow("bo", "ana")
    feed.drain()
    clock.advance(1)
    post = store.publish("ana", "x")
    feed.on_publish(post)
    feed.workers[feed.queue.partition_for("ana") % len(feed.workers)].crash_after = 0
    feed.drain()
    assert feed.crashes == 1 and feed.read("bo", 10) == [post]


def test_deleted_post_is_never_shown_while_the_removal_fanout_is_queued():
    """Bug: reads trusted the cached IDs. Until the removal fan-out reached a
    follower's timeline (seconds for a large account), the deleted post was
    still served. Hydrating IDs through the post store makes deletes immediate."""
    clock = FakeClock(1_700_000_000_000)
    svc = NewsFeedService(clock, fanout_factory=scaled_fanout(celebrity_threshold=50), auto_drain=False)
    svc.follow("bo", "ana")
    svc.drain()
    post = svc.publish("ana", "oops")
    svc.drain()
    svc.delete_post(post.post_id, "ana")
    assert svc.fanout.queue.depth() == 1 and svc.fanout.cache.length("bo") == 1
    assert svc.feed("bo").items == []


def test_cursor_keeps_recency_fallback_so_pages_do_not_mix_rankers():
    """Bug: page 1 was ranked by recency because the feature store timed out; page 2
    (store fast again) used the full ranking and the cursor pointed into a
    different order, so posts were repeated and others skipped."""
    clock = FakeClock(10_000 * MIN)
    calls = []
    affinity = AffinityStore()
    ranker = FeedRanker(affinity)
    features = FeatureStore(affinity, lambda: 500.0 if not calls.append(1) and len(calls) == 1 else 1.0)
    svc = NewsFeedService(clock, pipeline=RankingPipeline(ranker, features, timeout_ms=30))
    svc.follow("bo", "friend")
    svc.follow("bo", "news")
    for author in ("friend", "news", "friend", "news", "friend", "news"):
        clock.advance(MIN)
        svc.publish(author, author)
    affinity.record("bo", "friend", 5)
    page1 = svc.feed("bo", limit=3)
    page2 = svc.feed("bo", limit=3, cursor=page1.next_cursor)
    assert page1.ranking == page2.ranking == "recency_fallback"
    seen = [i.post.post_id for i in page1.items + page2.items]
    assert seen == sorted(seen, reverse=True) and len(set(seen)) == 6


def test_hide_seen_keeps_cursor_pages_exact():
    """Bug: the seen filter used "seen at any time". Page 1's items were marked seen,
    page 2 recomputed candidates without them and, had the filter applied after
    the cursor, items would shift. Filtering by "seen at or before as_of" only
    removes items that are before the cursor anyway, so paging stays exact."""
    clock = FakeClock(10 * MIN)
    svc = NewsFeedService(clock)
    svc.follow("bo", "ana")
    for i in range(7):
        clock.advance(MIN)
        svc.publish("ana", f"p{i}")
    shown = [i.post.text for i in svc.feed("bo", limit=2).items]  # an earlier session saw p6, p5
    clock.advance(MIN)
    pages, cursor = [], None
    while True:
        page = svc.feed("bo", limit=2, cursor=cursor, hide_seen=True)
        pages.append([i.post.text for i in page.items])
        cursor = page.next_cursor
        if cursor is None:
            break
    assert shown == ["p6", "p5"]
    assert pages == [["p4", "p3"], ["p2", "p1"], ["p0"]]


def test_rebuild_does_not_copy_celebrity_posts_into_timelines():
    """Bug: a cache-miss rebuild merged *every* followee's posts into the timeline,
    so celebrity posts (never fanned out on purpose) came back into millions of
    timelines after a node loss, and were also merged in again at read time."""
    clock, store, graph, feed = world(celebrity_threshold=2, ttl_ms=10_000)
    for fan in ("bo", "cy"):
        graph.follow(fan, "star")
    graph.follow("bo", "pal")
    clock.advance(1)
    feed.on_publish(store.publish("star", "s"))
    clock.advance(1)
    feed.on_publish(store.publish("pal", "p"))
    feed.drain()
    assert [p.author for p in feed.read("bo", 10)] == ["pal", "star"]
    assert feed.cache.length("bo") == 1  # only pal's post is cached; star's is pulled


def test_half_open_breaker_failure_reopens_for_a_full_cooldown():
    """Bug: a failed trial call in half-open state left the breaker half-open, so
    every read paid the full timeout again while the dependency was still down."""
    clock = FakeClock()
    breaker = CircuitBreaker(clock, failures=2, cooldown_ms=100)
    breaker.record(False)
    breaker.record(False)
    clock.advance(100)
    assert breaker.allow() and breaker.state == "half_open"
    breaker.record(False)
    assert breaker.state == "open" and not breaker.allow() and breaker.opens == 2
    clock.advance(99)
    assert breaker.state == "open"


def test_backfill_into_a_full_timeline_keeps_the_newest_posts():
    """Bug: backfill appended old posts and trimmed from the front, evicting the
    newest entries of a full timeline. Inserts are sorted; an entry older than
    everything kept is dropped instead."""
    cache = ShardedTimelineCache(1, max_len=3, clock=FakeClock())
    cache.put("bo", [(100, 10), (200, 20), (300, 30)])
    for key in [(1, 1), (2, 2), (3, 3)]:
        cache.insert("bo", key)
    assert cache.get("bo") == [(300, 30), (200, 20), (100, 10)]


def test_metric_labels_use_route_templates_not_user_names():
    """Bug: the route label was the raw path (/feed/ana, /feed/bo, ...), one time
    series per user: millions of series in Prometheus. Labels use templates."""
    svc = NewsFeedService(FakeClock(1_700_000_000_000))
    server = make_server(svc)
    serve_in_background(server)
    base = f"http://127.0.0.1:{server.server_address[1]}"
    try:
        for user in ("ana", "bo", "cy"):
            urllib.request.urlopen(f"{base}/feed/{user}", timeout=10).read()
        text = urllib.request.urlopen(f"{base}/metrics", timeout=10).read().decode()
    finally:
        server.shutdown()
        server.server_close()
    assert 'route="/feed/{user}",status="200"} 3' in text
    assert "/feed/ana" not in text and "/feed/bo" not in text
