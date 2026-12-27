"""Unit: fan-out (push, pull, hybrid), the read path, ranking, pagination and privacy.

Author: Animesh Kumar Dubey
"""

import pytest

from photofeed.feed import FeedCache, FeedConfig, decode_cursor, encode_cursor
from photofeed.service import ApiError
from tests.helpers import feed_ids, make_service, publish, users

pytestmark = pytest.mark.unit


def _star(strategy="hybrid", threshold=5, followers=8, **feed):
    svc, clock = make_service(feed=FeedConfig(strategy=strategy, threshold=threshold, **feed))
    star, *fans = users(svc, "star", *[f"fan{i}" for i in range(followers)])
    for f in fans:
        svc.follow(f, star)
    return svc, clock, star, fans


# -- feed cache ----------------------------------------------------------------------------
def test_feed_cache_is_bounded_ordered_and_skips_cold_viewers():
    c = FeedCache(cap=3)
    assert c.insert(1, 10, 9) == "cold"
    c.warm(1)
    for pid in (10, 30, 20, 40):
        c.insert(1, pid, 9)
    assert [p for p, _ in c.get(1)] == [40, 30, 20]  # newest first, oldest dropped
    assert c.insert(1, 30, 9) == "duplicate" and c.insert(1, 5, 9) == "too_old"
    assert c.memory_bytes() == 3 * FeedCache.ENTRY_BYTES + FeedCache.VIEWER_BYTES


def test_cursor_round_trip_and_garbage():
    assert decode_cursor(encode_cursor("s12", 40)) == ("s12", 40)
    with pytest.raises(ValueError):
        decode_cursor("!!not a cursor")


# -- strategies -----------------------------------------------------------------------------
@pytest.mark.parametrize("strategy,writes,pulled", [("push", 8, 0), ("pull", 0, 1), ("hybrid", 0, 1)])
def test_celebrity_post_cost_per_strategy(strategy, writes, pulled):
    svc, clock, star, fans = _star(strategy)
    before = svc.feed.stats["fanout_writes"]
    pid = publish(svc, clock, star, "big")
    assert svc.feed.stats["fanout_writes"] - before == writes
    page, stats = svc.read_feed(fans[0])
    assert [int(p["post_id"]) for p in page["posts"]] == [pid]
    assert stats.timelines_pulled == pulled


def test_normal_author_is_pushed_under_hybrid():
    svc, clock, star, fans = _star()
    pid = publish(svc, clock, fans[0], "small")
    svc.follow(fans[1], fans[0])
    assert svc.posts.get(pid).delivery == "push"
    page, stats = svc.read_feed(fans[1])
    assert int(page["posts"][0]["post_id"]) == pid and stats.cache_hit and stats.timelines_pulled == 0


def test_hysteresis_keeps_the_mode_near_the_threshold():
    svc, clock, star, fans = _star(threshold=5, followers=7)
    assert svc.feed.mode_for(star) == "pull"
    svc.unfollow(fans[0], star)
    svc.unfollow(fans[1], star)  # 5 followers: below the threshold but above 0.8 x 5 = 4
    assert svc.feed.mode_for(star) == "pull"
    svc.unfollow(fans[2], star)
    svc.unfollow(fans[3], star)  # 3 followers: below 4, back to push
    assert svc.feed.mode_for(star) == "push"


def test_pull_window_bounds_read_work_to_authors_who_posted_recently():
    svc, clock, star, fans = _star(pull_window_ms=3_600_000)
    publish(svc, clock, star, "old")
    assert svc.read_feed(fans[0])[1].timelines_pulled == 1
    clock.advance(2 * 3_600_000)
    assert svc.read_feed(fans[0])[1].timelines_pulled == 0  # no recent pull post: nothing to read
    assert feed_ids(svc, fans[0]) == []  # (the old post fell out of the window too)


def test_fanout_pages_followers_and_resumes_from_the_checkpoint():
    svc, clock, star, fans = _star("push", followers=7, followers_page=3)
    up_pid = publish(svc, clock, star, "paged", process=False)
    svc.process_pending()  # media, then fan-out: 3 pages of 3, 3, 1 followers
    assert all(feed_ids(svc, f) == [up_pid] for f in fans)
    pid = publish(svc, clock, star, "crash", process=False)
    svc.process_pending(max_jobs=1)  # media only
    svc.faults["fanout_crash_after"][pid] = 2  # dies in the first page after 2 writes, before the checkpoint
    assert svc.process_pending() == {"fanout_crash": 1}
    clock.advance(svc.cfg.visibility_ms + 1)
    svc.process_pending()
    assert all(feed_ids(svc, f).count(pid) == 1 for f in fans)
    assert svc.cache.duplicates == 2  # the replayed writes were no-ops


def test_follow_backfills_recent_posts():
    svc, clock = make_service()
    ann, ben = users(svc, "ann", "ben")
    pids = [publish(svc, clock, ann, f"p{i}") for i in range(3)]
    out = svc.follow(ben, ann)
    assert out == {"status": "following", "backfilled": 3}
    assert sorted(feed_ids(svc, ben)) == pids


def test_cold_cache_rebuilds_by_pulling_and_then_hits():
    svc, clock = make_service()
    ann, ben = users(svc, "ann", "ben")
    svc.follow(ben, ann)
    pid = publish(svc, clock, ann, "p")
    svc.cache.drop(ben)
    page, stats = svc.read_feed(ben)
    assert stats.cold_rebuild and stats.timelines_pulled == 1 and int(page["posts"][0]["post_id"]) == pid
    assert svc.read_feed(ben)[1].cache_hit


# -- ranking and pagination ------------------------------------------------------------------
def test_score_prefers_recent_close_and_engaging_posts():
    svc, clock = make_service()
    me, friend, other = users(svc, "me", "friend", "other")
    for a in (friend, other):
        svc.follow(me, a)
    old_friend = publish(svc, clock, friend, "f")
    clock.advance(60 * 60_000)
    new_other = publish(svc, clock, other, "o")
    order = feed_ids(svc, me)
    assert order == [new_other, old_friend]  # recency first
    for _ in range(10):
        svc.comment(me, old_friend, "nice")  # affinity to friend and engagement on the post
    page, _ = svc.read_feed(me)
    assert [int(p["post_id"]) for p in page["posts"]] == [old_friend, new_other]


def test_cursor_pages_are_stable_while_new_posts_arrive():
    svc, clock = make_service()
    me, a = users(svc, "me", "a")
    svc.follow(me, a)
    first = [publish(svc, clock, a, f"x{i}") for i in range(7)]
    page, _ = svc.read_feed(me, 3)
    watermark = int(page["watermark"])
    seen = [int(p["post_id"]) for p in page["posts"]]
    for i in range(4):
        publish(svc, clock, a, f"new{i}")
    while page["next_cursor"]:
        page, _ = svc.read_feed(me, 3, page["next_cursor"])
        seen += [int(p["post_id"]) for p in page["posts"]]
    assert sorted(seen) == first and len(seen) == len(set(seen))
    assert svc.new_posts(me, watermark) == {"new_posts": 4}
    assert svc.new_posts(me, int(svc.read_feed(me, 1)[0]["watermark"])) == {"new_posts": 0}  # a fresh page has them


def test_expired_session_answers_410_and_bad_cursor_400():
    svc, clock = make_service()
    me, a = users(svc, "me", "a")
    svc.follow(me, a)
    for i in range(3):
        publish(svc, clock, a, f"x{i}")
    page, _ = svc.read_feed(me, 1)
    clock.advance(svc.cfg.feed.session_ttl_ms + 1)
    with pytest.raises(ApiError) as e:
        svc.read_feed(me, 1, page["next_cursor"])
    assert e.value.status == 410
    with pytest.raises(ApiError) as e:
        svc.read_feed(me, 1, "garbage!")
    assert e.value.status == 400


def test_a_cursor_belongs_to_its_viewer():
    svc, clock = make_service()
    me, you, a = users(svc, "me", "you", "a")
    svc.follow(me, a)
    for i in range(3):
        publish(svc, clock, a, f"x{i}")
    page, _ = svc.read_feed(me, 1)
    with pytest.raises(ApiError) as e:
        svc.read_feed(you, 1, page["next_cursor"])
    assert e.value.status == 410


def test_sessions_are_capped_and_expired_ones_are_removed():
    svc, clock = make_service(feed=FeedConfig(sessions_max=3))
    me, a = users(svc, "me", "a")
    svc.follow(me, a)
    publish(svc, clock, a, "x0")
    svc.read_feed(me, 1)
    assert len(svc.feed.sessions) == 0  # everything fits on one page: nothing to come back to
    publish(svc, clock, a, "x1")
    first = svc.read_feed(me, 1)[0]["next_cursor"]
    for _ in range(3):
        svc.read_feed(me, 1)
    assert len(svc.feed.sessions) == 3
    with pytest.raises(ApiError) as e:
        svc.read_feed(me, 1, first)  # pushed out by newer sessions long before its 15 minutes
    assert e.value.status == 410
    clock.advance(svc.cfg.feed.session_ttl_ms + 1)
    svc.tick()
    assert len(svc.feed.sessions) == 0


def test_a_cold_rebuild_takes_only_the_newest_posts_of_each_author():
    svc, clock = make_service(feed=FeedConfig(pull_per_author=3))
    ann, ben = users(svc, "ann", "ben")
    svc.follow(ben, ann)
    pids = [publish(svc, clock, ann, f"p{i}") for i in range(5)]
    assert sorted(feed_ids(svc, ben)) == pids
    svc.cache.drop(ben)
    assert sorted(feed_ids(svc, ben)) == pids[-3:]


def test_cold_feeds_are_not_counted_as_fanout_writes():
    svc, clock = make_service()
    ann, ben, cat = users(svc, "ann", "ben", "cat")
    svc.follow(ben, ann)
    svc.follow(cat, ann)
    svc.cache.drop(ben)
    publish(svc, clock, ann, "p")
    assert svc.m_fanout_writes.value() == 1 and svc.feed.stats["fanout_skipped_cold"] == 1


def test_a_like_taken_back_gives_no_affinity():
    svc, clock = make_service()
    ann, ben = users(svc, "ann", "ben")
    pid = publish(svc, clock, ann, "p")
    before = svc.feed.score(ben, svc.posts.get(pid), clock.now_ms())
    for _ in range(10):
        svc.like(ben, pid)
        svc.like(ben, pid, liked=False)
    svc.aggregate_counters()
    assert svc.feed.score(ben, svc.posts.get(pid), clock.now_ms()) == before


# -- privacy -------------------------------------------------------------------------------------
def test_block_hides_cached_posts_on_the_next_read_and_page():
    svc, clock = make_service()
    ann, bob = users(svc, "ann", "bob")
    svc.follow(bob, ann)
    pids = [publish(svc, clock, ann, f"p{i}") for i in range(3)]
    page, _ = svc.read_feed(bob, 1)
    assert svc.cache.get(bob)  # ann's posts are still cached for bob
    svc.block(ann, bob)
    assert svc.read_feed(bob, 1, page["next_cursor"])[0]["posts"] == []  # the open session is filtered too
    assert feed_ids(svc, bob) == []
    with pytest.raises(ApiError):
        svc.follow(bob, ann)
    assert len(pids) == 3


def test_private_account_needs_an_approved_request():
    svc, clock = make_service()
    ann, bob = users(svc, "ann", "bob", private=("ann",))
    pid = publish(svc, clock, ann, "secret")
    assert svc.follow(bob, ann)["status"] == "requested"
    assert feed_ids(svc, bob) == []
    with pytest.raises(ApiError):
        svc.get_post(bob, pid)
    assert svc.approve(ann, bob)["backfilled"] == 1
    assert feed_ids(svc, bob) == [pid]
    svc.unfollow(bob, ann)
    assert feed_ids(svc, bob) == []


def test_deleted_post_disappears_from_feeds_and_the_cdn():
    svc, clock = make_service()
    ann, bob = users(svc, "ann", "bob")
    svc.follow(bob, ann)
    pid = publish(svc, clock, ann, "gone")
    url = svc.get_post(bob, pid)["media"]["feed"]
    path, q = url.split("?")
    exp, sig = (p.split("=")[1] for p in q.split("&"))
    assert svc.media_get(path, int(exp), sig)[0] == 200
    with pytest.raises(ApiError):
        svc.delete_post(bob, pid)  # only the author
    out = svc.delete_post(ann, pid)
    assert out["edge_entries_purged"] == 1 and feed_ids(svc, bob) == []
    assert svc.media_get(path, int(exp), sig)[0] == 404


def test_unfiltered_cache_is_the_leak():
    svc, clock = make_service(feed=FeedConfig(filter_on_read=False))
    ann, bob = users(svc, "ann", "bob")
    svc.follow(bob, ann)
    pid = publish(svc, clock, ann, "p")
    svc.block(ann, bob)
    assert feed_ids(svc, bob) == [pid]  # what the read-time filter exists to prevent
