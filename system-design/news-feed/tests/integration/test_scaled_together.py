"""Integration: the scaled fan-out shows the same feeds as push, pull and hybrid once drained,
and the service runs it end to end, including with background workers.

Author: Animesh Kumar Dubey
"""

import time

import pytest

from newsfeed import FakeClock, NewsFeedService, PullFeed, scaled_fanout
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
