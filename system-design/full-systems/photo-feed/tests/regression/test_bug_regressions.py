"""Named regressions: each test guards against one bug that is easy to reintroduce.

The test name says which bug (every name contains "bug"). Read the docstring
before "fixing" a failure.

Author: Animesh Kumar Dubey
"""

import struct
import subprocess
import sys
from pathlib import Path

import pytest

from photofeed.client import parse_signed, post_photo, sample_photo, upload
from photofeed.clock import FakeClock
from photofeed.counters import ShardedCounters
from photofeed.feed import FeedConfig
from photofeed.ids import EPOCH_MS, SnowflakeIds
from photofeed.media import MAGIC, Cdn, ObjectStore, Signer, decode_image
from photofeed.pipeline import JobQueue
from photofeed.service import ApiError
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
    rebuilds them by pulling the 20 newest posts of every followee."""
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
    clock.set_back(5)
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


def test_bug_nested_metadata_stops_all_background_work():
    """Bug: metadata of 100,000 nested lists raised RecursionError, which nobody caught. It ended
    the only background thread: no post was processed any more while /health said ok. Such a
    file is a corrupt upload, and an unexpected error costs one job one attempt."""
    svc, clock = make_service()
    ann, ben = users(svc, "ann", "ben")
    svc.follow(ben, ann)
    meta = b"[" * 100_000
    bad = post_photo(svc, ann, MAGIC + struct.pack(">III", 10, 10, len(meta)) + meta)
    good = publish(svc, clock, ann, "good")
    assert svc.posts.get(bad).status == "failed" and feed_ids(svc, ben) == [good]


def test_bug_a_job_that_kills_its_worker_is_redelivered_for_ever():
    """Bug: only fail() counted attempts. A photo that killed every worker never got there, so it
    was handed out again after each lease, for ever. receive() counts too: after the lease of
    the fourth attempt the job is a dead letter and the post is failed."""
    svc, clock = make_service()
    (ann,) = users(svc, "ann")
    pid = publish(svc, clock, ann, "poison", process=False)
    crashes = 0
    for _ in range(10):
        svc.faults["media_crash_after"][svc.posts.get(pid).upload_id] = 1
        crashes += svc.process_pending().get("media_crash", 0)
        clock.advance(svc.cfg.visibility_ms)
    assert crashes == 4 and len(svc.media_q.dead) == 1 and svc.posts.get(pid).status == "failed"


def test_bug_idempotency_key_reused_for_another_photo_loses_it():
    """Bug: a key was never compared with the request, so a second photo sent with a used key was
    answered 200 with the first post and never posted. That is a client bug and must be loud
    (422). A retry after the post was deleted is 410, not the deleted post."""
    svc, _ = make_service()
    (ann,) = users(svc, "ann")
    one, two = upload(svc, ann, sample_photo("one")), upload(svc, ann, sample_photo("two"))
    pid = int(svc.create_post(ann, one, "one", "k")[0]["post_id"])
    for up, caption in ((two, "one"), (one, "other")):
        with pytest.raises(ApiError) as e:
            svc.create_post(ann, up, caption, "k")
        assert (e.value.status, e.value.code) == (422, "idempotency_key_reused")
    svc.delete_post(ann, pid)
    with pytest.raises(ApiError) as e:
        svc.create_post(ann, one, "one", "k")
    assert e.value.status == 410


def test_bug_second_put_reopens_a_used_upload():
    """Bug: every PUT on a signed URL (valid 15 minutes) set the upload back to "uploaded", also
    after POST /posts had used it. The same upload could be posted twice, and the bytes could be
    swapped while the post was processing."""
    svc, _ = make_service()
    (ann,) = users(svc, "ann")
    data = sample_photo("one")
    got = svc.request_upload(ann, len(data))
    path, q = parse_signed(got["url"])

    def put(body):
        return svc.put_blob(path, int(q["expires"]), int(q["max"]), q["sig"], body)

    put(b"half a pho")
    put(data)  # before the post, the phone may send it again
    pid = int(svc.create_post(ann, got["upload_id"], "", "k1")[0]["post_id"])
    with pytest.raises(ApiError) as e:
        put(b"something else")
    assert (e.value.status, e.value.code) == (409, "upload_used")
    svc.process_pending()
    assert svc.posts.get(pid).status == "ready"
    with pytest.raises(ApiError):
        put(data)
    assert svc.store.keys("uploads/") == []


def test_bug_same_pixels_with_another_orientation_share_the_variants():
    """Bug: the content hash ignored the orientation. The second user's portrait photo got the
    landscape variants of the first one. The orientation is part of what the viewer sees."""
    svc, _ = make_service()
    ann, ben = users(svc, "ann", "ben")
    rows = {}
    for user, turn in ((ann, 1), (ben, 6)):
        pid = post_photo(svc, user, sample_photo("pic", 4032, 3024, orientation=turn))
        svc.process_pending()
        rows[turn] = svc.posts.media[svc.posts.get(pid).media_hash]
    full = {turn: (r.variants["full"]["width"], r.variants["full"]["height"]) for turn, r in rows.items()}
    assert full == {1: (2048, 1536), 6: (1536, 2048)}
    stored = decode_image(svc.store.get(f"originals/{rows[6].content_hash}"))
    assert stored.metadata == {"orientation": 6}  # and nothing else: no GPS, no camera


def test_bug_new_follower_of_a_quiet_celebrity_sees_nothing():
    """Bug: the backfill looked at the author's mode now. An account that had crossed the
    threshold without a new post was "pull", so nothing was backfilled, and readers did not pull
    it either because it had no pull post. What counts is how each post was delivered."""
    svc, clock = make_service(feed=FeedConfig(threshold=2))
    star, *fans = users(svc, "star", "f0", "f1", "f2", "f3", "f4")
    pid = publish(svc, clock, star, "before the fame")
    assert [svc.follow(f, star)["backfilled"] for f in fans] == [1] * 5
    assert all(feed_ids(svc, f) == [pid] for f in fans)


def test_bug_going_public_leaves_requests_pending():
    """Bug: a request to a private account stayed "requested" after the account went public.
    Following again changed nothing, while everybody else could follow at once."""
    svc, clock = make_service()
    ann, ben = users(svc, "ann", "ben", private=("ann",))
    pid = publish(svc, clock, ann, "p")
    assert svc.follow(ben, ann)["status"] == "requested"
    svc.set_private(ann, False)
    assert svc.follow(ben, ann)["status"] == "already" and feed_ids(svc, ben) == [pid]
    assert svc.graph.requests_of(ann) == [] and svc.graph.follower_count(ann) == 1


def test_bug_unlike_without_a_number_loses_to_an_older_like():
    """Bug: without a sequence number the server took its own counter, which started at 1. After a
    like with seq 1000, an unlike without one was version 1, so stale: the post stayed liked."""
    svc, clock = make_service()
    ann, ben = users(svc, "ann", "ben")
    pid = publish(svc, clock, ann, "p")
    svc.like(ben, pid, True, seq=1_000)
    out = svc.like(ben, pid, False)
    assert (out["result"], out["version"], out["liked"]) == ("changed", 1_001, False)


def test_bug_crash_between_the_post_row_and_the_job_leaves_it_processing(monkeypatch):
    """Bug: the row and the key were stored, then the process died before the media job was queued.
    The client's retry got the first post back and queued nothing, so it stayed "processing"."""
    svc, _ = make_service()
    (ann,) = users(svc, "ann")
    up = upload(svc, ann, sample_photo("p"))

    def dies(*_, **__):
        raise ConnectionError("the process died here")

    with monkeypatch.context() as m:
        m.setattr(svc.media_q, "put", dies)
        with pytest.raises(ConnectionError):
            svc.create_post(ann, up, "", "k")
    view, created = svc.create_post(ann, up, "", "k")
    svc.process_pending()
    assert not created and svc.get_post(ann, int(view["post_id"]))["status"] == "ready"


def test_bug_crash_between_ready_and_fanout_skips_every_follower(monkeypatch):
    """Bug: a worker marked the post ready and died before it queued the fan-out. The redelivered
    job saw "ready", said skipped, and no follower ever got the post."""
    svc, clock = make_service()
    ann, ben = users(svc, "ann", "ben")
    svc.follow(ben, ann)
    pid = publish(svc, clock, ann, "p", process=False)

    def dies(*_, **__):
        raise ConnectionError("the worker died here")

    with monkeypatch.context() as m:
        m.setattr(svc.fanout_q, "put", dies)
        svc.process_pending()
    assert svc.posts.get(pid).status == "ready" and feed_ids(svc, ben) == []
    clock.advance(svc.cfg.visibility_ms)
    svc.process_pending()
    assert feed_ids(svc, ben) == [pid] and svc.media_q.depth() == svc.fanout_q.depth() == 0


def test_bug_raw_uploads_with_the_gps_position_stay_in_storage():
    """Bug: only a post that became ready deleted its raw upload. The file of a story, a corrupt
    photo, a post deleted while processing and an upload nobody posted stayed for ever, with
    the place it was taken. The last one goes a day after its URL expired."""
    svc, clock = make_service()
    (ann,) = users(svc, "ann")
    svc.add_story(ann, upload(svc, ann, sample_photo("story")))
    svc.create_post(ann, upload(svc, ann, b"PFIMG1 broken"))
    svc.delete_post(ann, publish(svc, clock, ann, "regret", process=False))
    svc.tick()
    never_posted = upload(svc, ann, sample_photo("draft"))
    assert svc.store.keys("uploads/") == [f"uploads/{never_posted}"]
    clock.advance(svc.cfg.upload_url_ttl_ms + DAY_MS - 1)
    assert svc.tick()["uploads_swept"] == 0
    clock.advance(1)
    assert svc.tick()["uploads_swept"] == 1 and svc.store.keys("uploads/") == []


def test_bug_a_story_keeps_its_photo_for_ever():
    """Bug: a story marked its photo as used and nothing ever took the mark back. After one story,
    deleting the last post never deleted the photo and its old URL went on working."""
    svc, clock = make_service()
    ann, ben = users(svc, "ann", "ben")
    pid = publish(svc, clock, ann, "same")
    path, q = parse_signed(svc.get_post(ann, pid)["media"]["feed"])
    svc.add_story(ben, upload(svc, ben, sample_photo("same")))
    assert svc.delete_post(ann, pid)["media_shared"]  # the story still shows it
    assert svc.media_get(path, int(q["expires"]), q["sig"])[0] == 200
    clock.advance(DAY_MS)
    assert svc.tick()["stories_swept"] == 1
    assert svc.store.keys() == [] and svc.posts.media == {}


def test_bug_new_posts_pill_misses_a_post_that_became_ready_late():
    """Bug: the pill counted ids above the newest id of the first page. An id is given when the post
    is created, so a post that was still processing then, and ready later, was never counted."""
    svc, clock = make_service()
    me, ann, ben = users(svc, "me", "ann", "ben")
    svc.follow(me, ann)
    svc.follow(me, ben)
    slow = publish(svc, clock, ann, "slow", process=False)
    svc.faults["media_fail"][svc.posts.get(slow).upload_id] = 1
    quick = publish(svc, clock, ben, "quick")
    page, _ = svc.read_feed(me)
    assert [int(p["post_id"]) for p in page["posts"]] == [quick]
    assert svc.new_posts(me, int(page["watermark"])) == {"new_posts": 0}
    clock.advance(svc.cfg.max_backoff_ms)
    svc.process_pending()
    assert svc.new_posts(me, int(page["watermark"])) == {"new_posts": 1}
    mine = publish(svc, clock, me, "mine", process=False)
    page, _ = svc.read_feed(me)
    assert mine in [int(p["post_id"]) for p in page["posts"]]
    clock.advance(1)
    svc.process_pending()
    assert svc.new_posts(me, int(page["watermark"])) == {"new_posts": 0}  # my own post was on the page already


def test_bug_delete_tells_a_stranger_that_a_private_post_exists():
    """Bug: GET answered 404 for a private post, but DELETE answered 403 "not the author", so
    anybody could find out which ids exist. Who may not see a post gets the same 404."""
    svc, clock = make_service()
    ann, bob, cat = users(svc, "ann", "bob", "cat", private=("ann",))
    hidden, public = publish(svc, clock, ann, "p"), publish(svc, clock, cat, "q")
    for post, status in ((hidden, 404), (public, 403)):
        with pytest.raises(ApiError) as e:
            svc.delete_post(bob, post)
        assert e.value.status == status
