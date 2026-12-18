"""Named regressions: each test guards against one bug that is easy to reintroduce.

The test name says which bug (every name contains "bug"). Read the docstring
before "fixing" a failure.

Author: Animesh Kumar Dubey
"""

import subprocess
import sys
from pathlib import Path

import pytest

from photofeed.client import sample_photo, upload
from photofeed.clock import FakeClock
from photofeed.counters import ShardedCounters
from photofeed.feed import FeedConfig
from photofeed.ids import EPOCH_MS, SnowflakeIds
from photofeed.media import Cdn, ObjectStore, Signer
from photofeed.pipeline import JobQueue
from photofeed.sharding import stable_hash
from photofeed.stories import DAY_MS
from tests.helpers import feed_ids, make_service, publish, users

pytestmark = pytest.mark.regression

LESSON = Path(__file__).resolve().parents[2]


def test_bug_cached_feed_not_filtered_on_read_leaks_posts_after_a_block():
    """Bug: the read path trusted the feed cache. Fan-out had already written ann's post id
    into bob's cached feed; ann then blocked bob and bob still saw the post. Privacy is
    checked at read time on every page (follow, block, private, deleted), never only at
    fan-out time."""
    for filter_on_read, sees in ((False, 1), (True, 0)):
        svc, clock = make_service(feed=FeedConfig(filter_on_read=filter_on_read))
        ann, bob = users(svc, "ann", "bob")
        svc.follow(bob, ann)
        publish(svc, clock, ann, "p")
        svc.block(ann, bob)
        assert len(feed_ids(svc, bob)) == sees


def test_bug_offset_pagination_repeats_posts_when_new_posts_arrive():
    """Bug: page 2 was "rank everything again, skip 10". Three new posts pushed three posts of
    page 1 onto page 2, so the viewer saw them twice. The fix ranks once per session and the
    cursor is (session, offset); new posts wait for the "new posts" pill."""
    svc, clock = make_service()
    me, a = users(svc, "me", "a")
    svc.follow(me, a)
    for i in range(10):
        publish(svc, clock, a, f"x{i}")
    naive = svc.feed.naive_offset_page(me, 0, 5)
    session, _ = svc.read_feed(me, 5)
    for i in range(3):
        publish(svc, clock, a, f"new{i}")
    naive += svc.feed.naive_offset_page(me, 5, 5)
    assert len(naive) - len(set(naive)) == 3
    cursor_ids = [int(p["post_id"]) for p in session["posts"]]
    cursor_ids += [int(p["post_id"]) for p in svc.read_feed(me, 5, session["next_cursor"])[0]["posts"]]
    assert len(cursor_ids) == len(set(cursor_ids)) == 10


def test_bug_reordered_like_and_unlike_without_versions_leaves_the_post_liked():
    """Bug: like (seq 1), unlike (seq 2) sent from a phone arrived as unlike, like over two
    connections. Last arrival won, so the post stayed liked against the user's intent. Each
    intent carries the client's sequence number and older ones are ignored."""
    for versioned, liked in ((False, True), (True, False)):
        svc, clock = make_service(versioned_likes=versioned)
        ann, ben = users(svc, "ann", "ben")
        svc.follow(ben, ann)
        pid = publish(svc, clock, ann, "p")
        svc.like(ben, pid, False, seq=2)
        svc.like(ben, pid, True, seq=1)
        assert svc.likes.liked(pid, ben) is liked


def test_bug_single_counter_row_serialises_every_like_on_a_hot_post():
    """Bug: one counter row per post. A celebrity post took thousands of likes per second
    and every one waited for the same row lock (like p99 in seconds in load_simulation).
    The counter splits into 16 rows once a post passes 50 likes in a second; readers
    see the periodic sum."""
    for enabled, rows in ((False, 1), (True, 16)):
        c = ShardedCounters(FakeClock(0), enabled=enabled)
        touched = {c.incr(1, u, 1) for u in range(400)}
        assert c.shard_count(1) == rows and len(touched) == rows and c.exact(1) == 400


def test_bug_cdn_cache_key_with_the_signature_never_hits():
    """Bug: the edge cached by full URL. Every viewer's URL had its own expiry and signature,
    so the same image was a different object per viewer: hit ratio 0. The edge keys on the
    path and checks the signature itself; expiries are also rounded to a 10 minute bucket."""
    for key_includes_query, bucket, want in ((True, 0, 0.0), (False, 0, 0.5)):
        st = ObjectStore()
        st.put("media/h/feed", b"x", 10)
        cdn = Cdn(st, Signer(b"k"), ("e",), 1_000, bucket_ms=bucket, key_includes_query=key_includes_query)
        for now in (1_000, 2_000):  # two viewers a second apart: different expiries
            path, q = cdn.signed_url("/media/h/feed", now).split("?")
            exp, sig = (p.split("=")[1] for p in q.split("&"))
            cdn.get("e", path, int(exp), sig, now)
        assert cdn.hit_ratio() == want


def test_bug_expired_story_shows_while_the_ttl_sweeper_lags():
    """Bug: stories relied on the sweeper to disappear. The sweeper ran behind during a
    backlog and a 24 hour story was still served at 24h01m. Expiry is checked on read; the
    sweeper only reclaims storage."""
    for check_on_read, shown in ((False, 1), (True, 0)):
        svc, clock = make_service(stories_check_on_read=check_on_read)
        ann, ben = users(svc, "ann", "ben")
        svc.follow(ben, ann)
        svc.add_story(ann, upload(svc, ann, sample_photo("s")))
        clock.advance(DAY_MS + 60_000)
        assert len(svc.stories_for(ben)) == shown


def test_bug_author_dropping_below_the_threshold_hides_posts_made_while_pulled():
    """Bug: when a celebrity fell back under the threshold, readers stopped pulling their
    timeline, and the posts made in pull mode (never fanned out) vanished from feeds. Readers
    keep pulling an author for the pull window after their last pull-delivered post."""
    svc, clock = make_service(feed=FeedConfig(threshold=3))
    star, *fans = users(svc, "star", "f0", "f1", "f2", "f3")
    for f in fans:
        svc.follow(f, star)
    pulled = publish(svc, clock, star, "while-pulled")
    assert svc.posts.get(pulled).delivery == "pull"
    svc.unfollow(fans[3], star)
    svc.unfollow(fans[2], star)  # 2 followers: below 0.8 x 3, back to push
    pushed = publish(svc, clock, star, "after")
    assert svc.posts.get(pushed).delivery == "push"
    assert sorted(feed_ids(svc, fans[0])) == [pulled, pushed]


def test_bug_fanout_into_a_lost_feed_cache_creates_a_partial_feed():
    """Bug: after a cache node died, fan-out inserted the next post into the empty feed, which
    then looked warm and held only that one post. Fan-out skips cold feeds; the next read
    rebuilds them in full by pulling."""
    svc, clock = make_service()
    ann, ben = users(svc, "ann", "ben")
    svc.follow(ben, ann)
    old = [publish(svc, clock, ann, f"o{i}") for i in range(3)]
    svc.cache.drop(ben)
    new = publish(svc, clock, ann, "n")
    assert sorted(feed_ids(svc, ben)) == old + [new]


def test_bug_stale_ack_after_the_lease_expired_deletes_a_redelivered_job():
    """Bug: a slow worker acked a job after its visibility timeout; the job had been handed to
    a second worker, and the late ack deleted it while that worker was still running. Acks
    carry the receipt of the current lease and stale ones are refused."""
    clock = FakeClock(0)
    q = JobQueue(clock, "q", visibility_ms=100)
    q.put("k", {})
    slow = q.receive()
    clock.advance(101)
    fast = q.receive()
    assert not q.ack(slow) and q.depth() == 1
    assert q.ack(fast) and q.depth() == 0


def test_bug_snowflake_ids_go_backwards_when_the_clock_steps_back():
    """Bug: after an NTP step back of 5 ms the generator built ids from the earlier time and
    produced ids lower than ones already issued (and could repeat them). It keeps the last
    millisecond used and continues from it."""
    clock = FakeClock(EPOCH_MS + 1_000)
    gen = SnowflakeIds(clock)
    before = [gen.next_id(1) for _ in range(3)]
    clock.set_back(EPOCH_MS + 995)
    after = [gen.next_id(1) for _ in range(3)]
    assert before + after == sorted(set(before + after)) and gen.clock_backwards == 3


def test_bug_shard_chosen_with_pythons_randomised_hash():
    """Bug: the logical shard was hash(username) % 256. Python randomises str hashes per
    process, so each restart routed users to different shards. A stable BLAKE2b hash gives the
    same shard in every process."""
    code = "from photofeed.sharding import stable_hash; print(stable_hash('ann') % 256)"
    seen = set()
    for seed in ("1", "2", "3"):
        out = subprocess.run([sys.executable, "-c", code], cwd=LESSON, capture_output=True, text=True,
                             env={"PYTHONHASHSEED": seed, "PATH": "/usr/bin:/bin"}, check=True)
        seen.add(out.stdout.strip())
    assert seen == {str(stable_hash("ann") % 256)}


def test_bug_follow_during_a_relay_outage_never_delivers_the_followees_posts():
    """Bug: the follower list on the followee's shard is written by an outbox relay. While it
    was down, a new follower was missing from fan-out and never got the posts made meanwhile.
    Applying the follower row backfills the follower's feed with recent posts."""
    svc, clock = make_service()
    ann, ben = users(svc, "ann", "ben")
    svc.graph.relay_down = True
    svc.follow(ben, ann)
    during = publish(svc, clock, ann, "during")
    assert svc.graph.follower_count(ann) == 0
    svc.graph.relay_down = False
    assert svc.relay_follows() == 1
    after = publish(svc, clock, ann, "after")
    assert sorted(feed_ids(svc, ben)) == [during, after]


def test_bug_author_does_not_see_their_own_post_until_processing_finishes():
    """Bug: the feed only held ready posts, so an author who had just posted saw nothing and
    posted again. The author's own recent posts are merged into their feed in every state
    but failed (read your own write); followers see them only when ready."""
    svc, clock = make_service()
    ann, ben = users(svc, "ann", "ben")
    svc.follow(ben, ann)
    pid = publish(svc, clock, ann, "mine", process=False)
    assert feed_ids(svc, ann) == [pid] and feed_ids(svc, ben) == []


def test_bug_retried_post_without_an_idempotency_key_creates_a_second_post():
    """Bug: the client timed out on POST /posts and retried; the first request had succeeded,
    so the photo was posted twice and fanned out twice. With an Idempotency-Key the retry
    returns the first post; without one, a reused upload is refused (409)."""
    svc, clock = make_service()
    (ann,) = users(svc, "ann")
    up = upload(svc, ann, sample_photo("dup"))
    a, _ = svc.create_post(ann, up, "", "key-1")
    b, created = svc.create_post(ann, up, "", "key-1")
    assert a["post_id"] == b["post_id"] and not created and svc.media_q.depth() == 1


def test_bug_deleted_post_still_served_from_cdn_edges():
    """Bug: deleting a post removed the database row but the edges kept the image for its
    full cache lifetime (a year, the paths are immutable). Deleting the last post that uses
    a content hash deletes the objects and purges every edge."""
    svc, clock = make_service()
    (ann,) = users(svc, "ann")
    pid = publish(svc, clock, ann, "gone")
    path, q = svc.get_post(ann, pid)["media"]["feed"].split("?")
    exp, sig = (p.split("=")[1] for p in q.split("&"))
    assert svc.media_get(path, int(exp), sig)[2] == "MISS"
    assert svc.media_get(path, int(exp), sig)[2] == "HIT"
    svc.delete_post(ann, pid)
    assert svc.media_get(path, int(exp), sig)[0] == 404
