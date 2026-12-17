"""Named regressions: each test guards against one bug that is easy to reintroduce.

The test name says which bug. Read the docstring before "fixing" a failure.

Author: Animesh Kumar Dubey
"""

import os
import subprocess
import sys
from pathlib import Path

import pytest

from newsfeed import (
    FakeClock,
    FeedRanker,
    FollowGraph,
    HybridFeed,
    NewsFeedService,
    Post,
    PostStore,
    PullFeed,
    PushFeed,
    SequentialIds,
)

pytestmark = pytest.mark.regression

FOLDER = Path(__file__).resolve().parents[2]
MIN = 60_000


def world():
    clock = FakeClock(0)
    store, graph = PostStore(clock, SequentialIds()), FollowGraph()
    return clock, store, graph


def test_hybrid_keeps_posts_of_author_who_drops_below_threshold():
    """Bug: the read path pulled only authors who are celebrities *now*. Posts made
    while an author was a celebrity were never pushed, so when the author lost
    followers and dropped below the threshold those posts vanished from feeds."""
    clock, store, graph = world()
    for fan in ("a", "b", "c"):
        graph.follow(fan, "star")
    feed = HybridFeed(store, graph, celebrity_threshold=3)
    clock.advance(1)
    famous = store.publish("star", "while famous")
    feed.on_publish(famous)
    graph.unfollow("c", "star")
    feed.on_unfollow("c", "star")
    assert not feed.is_celebrity("star")
    assert feed.read("a", 10) == [famous]


def test_hybrid_shows_no_duplicate_when_author_crosses_threshold():
    """Bug: an author with both pushed and pulled posts appeared twice in the
    merged feed because the merge did not drop repeated post IDs."""
    clock, store, graph = world()
    graph.follow("a", "star")
    feed = HybridFeed(store, graph, celebrity_threshold=2)
    clock.advance(1)
    pushed = store.publish("star", "before fame")
    feed.on_publish(pushed)
    graph.follow("b", "star")
    clock.advance(1)
    pulled = store.publish("star", "after fame")
    feed.on_publish(pulled)
    assert feed.read("a", 10) == [pulled, pushed]


def test_cursor_pagination_does_not_repeat_posts_when_new_posts_arrive():
    """Bug: paging by offset. Two posts arriving between page 1 and page 2 shift
    everything down, so page 2 starts with two posts already shown."""
    clock = FakeClock(0)
    svc = NewsFeedService(clock)
    svc.follow("bo", "ana")
    for i in range(6):
        clock.advance(MIN)
        svc.publish("ana", str(i))
    page1 = svc.feed("bo", limit=3)
    clock.advance(MIN)
    svc.publish("ana", "new a")
    svc.publish("ana", "new b")
    page2 = svc.feed("bo", limit=3, cursor=page1.next_cursor)
    ids1 = {i.post.post_id for i in page1.items}
    assert not ids1 & {i.post.post_id for i in page2.items}
    assert [i.post.text for i in page2.items] == ["2", "1", "0"]


def test_cursor_freezes_recency_so_scores_do_not_drift_between_pages():
    """Bug: later pages scored recency against "now" instead of the cursor's
    ``as_of``. Every score dropped as minutes passed, so the "strictly after
    (score, id)" filter compared numbers from two different clocks and
    returned posts from page 1 again."""
    clock = FakeClock(0)
    svc = NewsFeedService(clock)
    svc.follow("bo", "ana")
    for i in range(4):
        clock.advance(MIN)
        svc.publish("ana", str(i))
    page1 = svc.feed("bo", limit=2)
    clock.advance(30 * MIN)
    page2 = svc.feed("bo", limit=2, cursor=page1.next_cursor)
    assert [i.post.text for i in page2.items] == ["1", "0"]
    assert [i.score for i in page2.items] == [1_438, 1_437]


def test_equal_scores_page_without_gaps_or_repeats():
    """Bug: a cursor holding only the score. Posts with the same score as the last
    item of a page were skipped (``score < last``) or repeated (``<=``); the
    post ID makes the order total."""
    clock = FakeClock(0)
    svc = NewsFeedService(clock)
    svc.follow("bo", "ana")
    for i in range(5):
        svc.publish("ana", str(i))  # same millisecond -> same score
    seen, cursor = [], None
    while True:
        page = svc.feed("bo", limit=2, cursor=cursor)
        seen += [i.post.text for i in page.items]
        cursor = page.next_cursor
        if not cursor:
            break
    assert seen == ["4", "3", "2", "1", "0"]


def test_same_millisecond_posts_merge_in_publish_order():
    """Bug: merging by ``created_at`` alone. Two posts in the same millisecond
    came out in a different order from push and pull, so the strategies
    disagreed and pages could swap them."""
    clock, store, graph = world()
    graph.follow("bo", "ana")
    graph.follow("bo", "cy")
    push, pull = PushFeed(store, graph), PullFeed(store, graph)
    for author in ("ana", "cy", "ana"):
        post = store.publish(author, author)
        push.on_publish(post)
        pull.on_publish(post)
    assert [p.post_id for p in push.read("bo", 10)] == [3, 2, 1]
    assert [p.post_id for p in pull.read("bo", 10)] == [3, 2, 1]


def test_unfollow_removes_already_pushed_posts():
    """Bug: unfollow only removed the graph edge. Posts already pushed into the
    feed cache stayed visible until they aged out."""
    clock, store, graph = world()
    graph.follow("bo", "ana")
    feed = PushFeed(store, graph)
    feed.on_publish(store.publish("ana", "hi"))
    graph.unfollow("bo", "ana")
    feed.on_unfollow("bo", "ana")
    assert feed.read("bo", 10) == []


def test_follow_backfills_recent_posts_into_push_cache():
    """Bug: a new follower saw nothing from the account they just followed until
    its next post, because push only acts at publish time."""
    clock, store, graph = world()
    feed = PushFeed(store, graph)
    old = store.publish("ana", "already there")
    feed.on_publish(old)
    graph.follow("bo", "ana")
    feed.on_follow("bo", "ana")
    assert feed.read("bo", 10) == [old]


def test_recency_never_goes_negative_for_old_posts():
    """Bug: ``recency = horizon - age`` without a floor. Week-old posts got large
    negative scores, so affinity could no longer lift an old post from a close
    friend above a stranger's equally old one in a predictable way, and the
    cursor's non-negative score check rejected valid pages."""
    post = Post(1, "ana", "t", created_at=0)
    assert FeedRanker().score("bo", post, as_of=7 * 24 * 60 * MIN).recency == 0


def test_feed_order_does_not_depend_on_pythonhashseed():
    """Bug: followers kept in a ``set``. Python salts string hashes per process,
    so fan-out order (and any tie broken by it) changed between runs."""
    script = (
        "from newsfeed.workload import run, Workload\n"
        "print(run('hybrid', Workload(users=60, posts=80, reads=60), 10))\n"
    )
    outputs = set()
    for seed in ("1", "2", "random"):
        env = {**os.environ, "PYTHONHASHSEED": seed, "PYTHONPATH": str(FOLDER)}
        result = subprocess.run([sys.executable, "-c", script], env=env, cwd=FOLDER,
                                capture_output=True, text=True, check=True)
        outputs.add(result.stdout)
    assert len(outputs) == 1
