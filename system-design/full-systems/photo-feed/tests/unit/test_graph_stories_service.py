"""Unit: the social graph and its relay, stories, validation, partitioning and cache loss.

Author: Animesh Kumar Dubey
"""

import pytest

from photofeed.client import sample_photo, upload
from photofeed.graph import SocialGraph, User
from photofeed.ids import id_shard
from photofeed.stories import DAY_MS, StoryStore
from photofeed.service import ApiError
from tests.helpers import feed_ids, make_service, publish, users

pytestmark = pytest.mark.unit


def _graph(*ids):
    g = SocialGraph()
    for i in ids:
        g.add_user(User(i, f"u{i}", False, 0))
    return g


def test_follow_writes_both_lists_through_the_outbox():
    g = _graph(1, 2)
    g.relay_down = True
    assert g.follow(1, 2) == "following"
    assert g.follows(1, 2) and g.follower_count(2) == 0 and g.outbox_depth() == 1
    g.relay_down = False
    assert g.relay() == [("add", 2, 1)]
    assert g.followers_page(2) == [1] and g.outbox_depth() == 0
    assert g.relay() == []  # idempotent


def test_follow_statuses():
    g = _graph(1, 2, 3)
    g.set_private(3, True)
    assert g.follow(1, 1) == "self"
    assert g.follow(1, 2) == "following" and g.follow(1, 2) == "already"
    assert g.follow(1, 3) == "requested" and g.requests_of(3) == [1]
    g.block(2, 1)
    assert g.follow(1, 2) == "blocked" and not g.follows(1, 2) and g.blocked_either(1, 2)
    g.unblock(2, 1)
    assert not g.blocked_either(1, 2)


def test_followers_page_walks_in_order():
    g = _graph(*range(1, 12))
    for f in range(2, 12):
        g.follow(f, 1)
    first = g.followers_page(1, limit=4)
    second = g.followers_page(1, after=first[-1], limit=4)
    assert first == [2, 3, 4, 5] and second == [6, 7, 8, 9]


def test_story_store_expires_on_read_even_before_the_sweep():
    s = StoryStore()
    s.add(1, 7, "h", 0)
    assert len(s.active(7, DAY_MS - 1)) == 1
    assert s.active(7, DAY_MS) == [] and s.count() == 1
    assert [x.story_id for x in s.sweep(DAY_MS)] == [1] and s.count() == 0


def test_service_stories_respect_privacy_and_ttl():
    svc, clock = make_service()
    ann, bob, cat = users(svc, "ann", "bob", "cat", private=("ann",))
    svc.follow(bob, ann)
    svc.approve(ann, bob)
    svc.add_story(ann, upload(svc, ann, sample_photo("s")))
    assert len(svc.stories_for(bob)) == 1 and svc.stories_for(cat) == []
    clock.advance(DAY_MS + 1)
    assert svc.stories_for(bob) == [] and svc.tick()["stories_swept"] == 1


def test_validation_errors():
    svc, _ = make_service()
    (ann,) = users(svc, "ann")
    for call, status in [(lambda: svc.create_user("Bad Name"), 400), (lambda: svc.create_user("ann"), 409),
                         (lambda: svc.create_user("ann\n"), 400), (lambda: svc.comments(12345, 99), 404),
                         (lambda: svc.follow(ann, ann), 400), (lambda: svc.block(ann, ann), 400),
                         (lambda: svc.follow(ann, 12345), 404), (lambda: svc.request_upload(ann, 0), 400),
                         (lambda: svc.create_post(ann, "up-nope"), 404), (lambda: svc.get_post(ann, 99), 404),
                         (lambda: svc.approve(ann, ann), 404)]:
        with pytest.raises(ApiError) as e:
            call()
        assert e.value.status == status


def test_posts_live_on_the_authors_logical_shard():
    svc, clock = make_service()
    (ann,) = users(svc, "ann")
    pid = publish(svc, clock, ann, "p")
    assert id_shard(pid) == id_shard(ann) == svc.shard_map.logical_for("ann")
    assert id_shard(ann) in svc.rows_per_logical()


def test_rebalance_adds_a_node_and_routing_still_works():
    svc, clock = make_service()
    names = [f"u{i}" for i in range(40)]
    ids = users(svc, *names)
    for i in ids[1:]:
        svc.follow(i, ids[0])
    pid = publish(svc, clock, ids[0], "p")
    plan = svc.rebalance("db-4")
    assert plan["moved_shards"] > 0 and "db-4" in svc.shard_map.nodes
    assert feed_ids(svc, ids[5]) == [pid]


@pytest.mark.parametrize("node,status", [(["x"], 400), (7, 400), ("", 400), ("a b", 400), ("x" * 65, 400),
                                         ("db-0", 409)])
def test_a_refused_node_name_leaves_the_map_as_it_was(node, status):
    svc, _ = make_service()
    users(svc, "ann")
    with pytest.raises(ApiError) as e:
        svc.rebalance(node)
    assert e.value.status == status
    assert svc.shard_map.nodes == ["db-0", "db-1", "db-2", "db-3"]
    assert svc.rebalance()["load_after"].keys() == set(svc.shard_map.nodes)  # and the next call works


def test_losing_a_cache_node_makes_feeds_cold_not_wrong():
    svc, clock = make_service()
    ann, *fans = users(svc, "ann", *[f"f{i}" for i in range(12)])
    for f in fans:
        svc.follow(f, ann)
    pid = publish(svc, clock, ann, "p")
    cold = svc.lose_cache_node("db-0")
    assert cold >= 1
    publish(svc, clock, ann, "q")  # fan-out skips cold feeds instead of creating partial ones
    assert all(len(feed_ids(svc, f)) == 2 and pid in feed_ids(svc, f) for f in fans)
