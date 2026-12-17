"""Integration: push, pull and hybrid replay the same network and must show the same feeds,
and the service combines hybrid fan-out, ranking and pagination.

Author: Animesh Kumar Dubey
"""

import pytest

from newsfeed import FakeClock, NewsFeedService
from newsfeed.workload import Workload, comparison, run, threshold_sweep

pytestmark = pytest.mark.integration

SMALL = Workload(users=120, celebrities=3, posts=300, reads=400, seed=11)


def test_all_strategies_return_identical_feeds():
    digests = {run(name, SMALL, threshold=30)["feeds_digest"] for name in ("push", "pull", "hybrid")}
    assert len(digests) == 1


def test_each_strategy_moves_work_where_expected():
    result = comparison(SMALL, threshold=30)["strategies"]
    push, pull, hybrid = result["push"], result["pull"], result["hybrid"]
    assert push["timeline_reads"] == 0 and pull["feed_writes"] == 0
    assert hybrid["feed_writes"] < push["feed_writes"]
    assert hybrid["timeline_reads"] < pull["timeline_reads"]


def test_threshold_sweep_runs_from_pull_to_push():
    sweep = threshold_sweep(SMALL, thresholds=(1, 10**9))
    assert sweep[0]["feed_writes"] == 0
    assert sweep[-1]["timeline_reads"] == 0
    assert sweep[-1]["feed_writes"] == run("push", SMALL)["feed_writes"]


@pytest.fixture
def service():
    clock = FakeClock(1_700_000_000_000)
    return NewsFeedService(clock, celebrity_threshold=3), clock


def test_service_mixes_pushed_and_pulled_posts_in_ranked_order(service):
    svc, clock = service
    for fan in ("bo", "cy", "di"):
        svc.follow(fan, "star")
    svc.follow("bo", "pal")
    pal_post = svc.publish("pal", "lunch?")
    clock.advance(30 * 60_000)
    star_post = svc.publish("star", "new album")
    page = svc.feed("bo", limit=10)
    assert [i.post.post_id for i in page.items] == [star_post.post_id, pal_post.post_id]
    # Bo likes pal twice: two hours of affinity beat 30 minutes of freshness.
    svc.like("bo", pal_post.post_id)
    svc.like("bo", pal_post.post_id)
    page = svc.feed("bo", limit=10)
    assert [i.post.author for i in page.items] == ["pal", "star"]
    assert svc.stats()["work"]["timeline_reads"] == 2


def test_service_pagination_is_stable_while_posts_arrive(service):
    svc, clock = service
    svc.follow("bo", "ana")
    for i in range(7):
        clock.advance(60_000)
        svc.publish("ana", f"old {i}")
    first = svc.feed("bo", limit=3)
    for i in range(5):
        clock.advance(60_000)
        svc.publish("ana", f"new {i}")
    seen = [i.post.text for i in first.items]
    cursor = first.next_cursor
    while cursor:
        page = svc.feed("bo", limit=3, cursor=cursor)
        seen += [i.post.text for i in page.items]
        cursor = page.next_cursor
    assert seen == [f"old {i}" for i in range(6, -1, -1)]
    assert [i.post.text for i in svc.feed("bo", limit=2).items] == ["new 4", "new 3"]


def test_service_validates_input(service):
    svc, _ = service
    with pytest.raises(ValueError):
        svc.feed("bo", limit=0)
    with pytest.raises(ValueError):
        svc.feed("bo", cursor="nonsense")
    with pytest.raises(KeyError):
        svc.like("bo", 404)
    assert svc.unfollow("bo", "ana") is False
