"""Named regressions for the scaled feed: each test guards one bug that is easy to reintroduce.

The test name says which bug. Read the docstring before "fixing" a failure.

Author: Animesh Kumar Dubey
"""

import time
import urllib.request

import pytest

from newsfeed import (
    AffinityStore,
    CircuitBreaker,
    FakeClock,
    FeatureStore,
    FeedRanker,
    FollowGraph,
    HybridFeed,
    NewsFeedService,
    PostStore,
    PushFeed,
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
    """Bug: the seen filter used "seen at any time". While bo scrolls on the phone,
    bo's laptop shows posts that the phone has not reached yet; page 2 on the
    phone then left them out. Filtering by "seen at or before as_of" only hides
    what was seen before this scroll began, so paging stays exact."""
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
        clock.advance(MIN)
        svc.feed("bo", limit=6)  # the laptop shows p6 ... p1 now, after this scroll began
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


@pytest.mark.parametrize("make", [
    lambda store, graph, clock: PushFeed(store, graph, cache_size=5),
    lambda store, graph, clock: HybridFeed(store, graph, cache_size=5),
    lambda store, graph, clock: ScaledFeed(store, graph, clock, max_len=5),
], ids=["push", "hybrid", "scaled"])
def test_unfollow_of_a_chatty_author_brings_back_the_posts_it_pushed_out(make):
    """Bug: unfollow only removed entries. When a chatty author had filled the
    bounded timeline, the older posts of everybody else had been trimmed, so
    after the unfollow the feed was empty although followed authors had posts."""
    clock = FakeClock(1_000)
    store, graph = PostStore(clock, SequentialIds()), FollowGraph()
    feed = make(store, graph, clock)
    for author in ("quiet", "chatty"):
        graph.follow("bo", author)
        feed.on_follow("bo", author)
    important = store.publish("quiet", "important")
    feed.on_publish(important)
    for i in range(8):
        clock.advance(1)
        feed.on_publish(store.publish("chatty", str(i)))
    getattr(feed, "drain", lambda: None)()
    assert important not in feed.read("bo", 5)
    graph.unfollow("bo", "chatty")
    feed.on_unfollow("bo", "chatty")
    pulls = feed.counters.timeline_reads
    assert feed.read("bo", 5) == [important]
    assert feed.counters.timeline_reads == pulls  # it is back in the timeline, not pulled on every read


@pytest.mark.parametrize("options", [{"cache_size": 250}, {"fanout_factory": scaled_fanout(max_len=250)}],
                         ids=["hybrid", "scaled"])
def test_old_cursor_still_finds_its_page_after_hundreds_of_new_posts(options):
    """Bug: page 2 was cut from the bounded timeline alone. New posts that arrived
    after page 1 had pushed the older ones out of it, so page 2 was empty."""
    clock = FakeClock(1_700_000_000_000)
    svc = NewsFeedService(clock, **options)
    svc.follow("bo", "ana")
    for i in range(100):
        clock.advance(1_000)
        svc.publish("ana", f"old {i}")
    page1 = svc.feed("bo", limit=50)
    for i in range(250):
        clock.advance(1_000)
        svc.publish("ana", f"new {i}")
    page2 = svc.feed("bo", limit=50, cursor=page1.next_cursor)
    assert [i.post.text for i in page1.items + page2.items] == [f"old {i}" for i in range(99, -1, -1)]


def test_deleting_a_celebrity_post_does_not_fill_the_fanout_queue():
    """Bug: a delete queued removal tasks for every follower also for pulled
    authors, whose posts are in no timeline. They filled the partition, and the
    next ordinary author on it was refused and moved to the pull path."""
    clock, store, graph, feed = world(celebrity_threshold=10, partitions=1, queue_capacity=20, batch_size=2)
    for i in range(60):
        graph.follow(f"u{i}", "star")
    graph.follow("u1", "ana")
    clock.advance(1)
    post = store.publish("star", "x")
    feed.on_publish(post)
    store.delete(post.post_id)
    feed.on_delete(post, graph.followers("star"))
    assert feed.queue.depth() == 0
    clock.advance(1)
    feed.on_publish(store.publish("ana", "hi"))
    assert feed.pulled_authors == ["star"] and feed.spilled_posts == 0


def test_failing_fanout_task_is_retried_and_does_not_stop_the_other_partitions():
    """Bug: only the injected WorkerCrash was handled. Any other exception (a cache
    node that does not answer) left its task in flight for ever, so its partition
    never moved again, and the crash counter stayed at 0."""
    clock, store, graph, feed = world(partitions=2, workers=1)
    authors = {feed.queue.partition_for(a): a for a in ("ana", "bo", "cy", "di", "ed", "flo")}
    sick, well = authors[0], authors[1]
    for author in (sick, well):
        graph.follow("reader", author)
        feed.on_follow("reader", author)
    feed.drain()
    insert, down = feed.cache.insert, True

    def flaky(user, key):
        if down and user == "reader" and store.get(key[1]).author == sick:
            raise ConnectionError("cache node gone")
        return insert(user, key)

    feed.cache.insert = flaky
    clock.advance(1)
    posts = [store.publish(sick, "one"), store.publish(well, "two"), store.publish(sick, "three")]
    for post in posts:
        feed.on_publish(post)
    assert feed.drain() == 1 and feed.crashes == 1  # returns, does not spin on the sick partition
    assert feed.read("reader", 10) == [posts[1]] and feed.queue.depth() == 2
    down = False
    assert feed.drain() == 2
    assert feed.read("reader", 10) == posts[::-1]


def test_background_workers_survive_a_failing_task():
    """Bug: the same exception ended the background thread without a word, and
    start_workers() refused to start a new one because it thought it still ran."""
    svc = NewsFeedService(FakeClock(1_000), fanout_factory=scaled_fanout(partitions=1), auto_drain=False)
    svc.follow("bo", "ana")
    svc.drain()
    insert, failures = svc.fanout.cache.insert, [ConnectionError("cache node gone")] * 3
    post = svc.publish("ana", "hi")

    def flaky(user, key):
        if failures:
            raise failures.pop()
        return insert(user, key)

    svc.fanout.cache.insert = flaky
    svc.start_workers(interval_s=0.001)
    try:
        deadline = time.monotonic() + 10
        while svc.stats()["queue_depth"] and time.monotonic() < deadline:
            time.sleep(0.002)
    finally:
        svc.stop_workers()
    assert svc.stats()["queue_depth"] == 0
    assert [i.post for i in svc.feed("bo").items] == [post]
    assert svc.registry.get("fanout_worker_crashes_total").value() == 3


def test_author_can_still_post_after_the_wall_clock_steps_back(monkeypatch):
    """Bug: an NTP correction of one millisecond made every new post of an author
    who had already posted a 400 "clock went backwards" until the time had caught up."""
    wall = [1_700_000_000_000]
    monkeypatch.setattr("newsfeed.clock.time.time_ns", lambda: wall[0] * 1_000_000)
    svc = NewsFeedService()
    first = svc.publish("ana", "one")
    wall[0] -= 5_000
    second = svc.publish("ana", "two")
    assert [i.post for i in svc.feed("ana").items] == [second, first]


def hot_world(**options):
    clock = FakeClock(1_700_000_000_000)
    svc = NewsFeedService(clock, fanout_factory=scaled_fanout(celebrity_threshold=2, hot_cache_ttl_ms=250, **options))
    for fan in ("bo", "cy"):
        svc.follow(fan, "star")
    return clock, svc


def test_hot_cache_still_protects_the_store_after_a_delete_and_on_page_two():
    """Bug: the hot copy held exactly as many posts as a read asks for. One deleted
    post, or one new post after page 1, made it one too short, and then every
    single read of that celebrity went to the post store."""
    clock, svc = hot_world()
    posts = []
    for i in range(500):
        clock.advance(1_000)
        posts.append(svc.publish("star", str(i)))
    page1 = svc.feed("bo")
    svc.delete_post(posts[-5].post_id, "star")
    reads = svc.fanout.counters.timeline_reads
    for _ in range(20):
        svc.feed("bo")
    assert svc.fanout.counters.timeline_reads == reads
    clock.advance(1_000)
    svc.publish("star", "new")
    svc.feed("cy")  # loads the copy again
    reads = svc.fanout.counters.timeline_reads
    for _ in range(20):
        svc.feed("bo", cursor=page1.next_cursor)
    assert svc.fanout.counters.timeline_reads == reads


def test_hot_cache_that_holds_every_post_of_an_author_is_not_bypassed():
    """Bug: an author who grew past the depth of the copy while it was still fresh
    was read from the store every time until the copy ran out."""
    clock, svc = hot_world(hot_cache_depth=5)
    for i in range(4):
        svc.publish("star", str(i))
    svc.feed("bo")
    for i in range(4):
        svc.publish("star", f"new {i}")
    reads = svc.fanout.counters.timeline_reads
    svc.feed("bo")
    assert svc.fanout.counters.timeline_reads == reads


def test_celebrity_sees_their_own_new_post_despite_the_hot_cache():
    """Bug: with the hot cache on and no cached timeline of their own (TTL mode),
    a celebrity's own feed came from the stale copy: their new post was missing."""
    clock, svc = hot_world(ttl_ms=60_000)
    svc.publish("star", "one")
    svc.feed("bo")  # fills the hot copy
    clock.advance(10)
    svc.publish("star", "two")
    assert [i.post.text for i in svc.feed("star").items] == ["two", "one"]
    assert [i.post.text for i in svc.feed("bo").items] == ["one"]  # followers wait for the copy to run out


def test_reading_the_feed_of_an_unknown_name_stores_nothing():
    """Bug: every made-up name in GET /feed/<name> left a timeline and an
    impression log in memory for ever."""
    svc = NewsFeedService(FakeClock(1_000), fanout_factory=scaled_fanout())
    for i in range(50):
        assert svc.feed(f"nobody{i}").items == []
    assert svc.fanout.cache.timelines() == 0 and svc.pipeline.seen._seen == {}
