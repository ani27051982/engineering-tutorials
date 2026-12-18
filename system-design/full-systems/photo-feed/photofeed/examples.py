"""The six worked examples. Each returns plain data that is written to a golden JSON file.

1. :func:`upload_pipeline`: pre-signed upload, processing state, variants,
   metadata stripped, retries with jitter, a worker crash, a dead letter,
   idempotent post creation and content-addressed dedupe.
2. :func:`fanout_strategies`: push, pull and hybrid on one network (write
   amplification, read work, the same feed), the threshold hysteresis.
3. :func:`ranking_pagination`: the score, a cursor that stays stable while
   posts arrive and likes change, the offset bug, the "new posts" count.
4. :func:`likes_at_scale`: sharded counters on a hot post, aggregation and
   read your own like, reordered like/unlike, drift repair, display.
5. :func:`privacy_and_delivery`: the cached-feed leak and its fix, private
   accounts, deletes and CDN purge, signed URLs, the CDN cache-key bug,
   stories expiring with a lagging sweeper.
6. :func:`partitioning`: logical shards on nodes, adding a node versus
   hash mod N, routing by id, a celebrity's shard, the cross-shard follow
   relay and the ID generator under clock trouble.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import random

from photofeed.client import parse_signed, post_photo, sample_photo, upload
from photofeed.clock import FakeClock
from photofeed.counters import approx_display
from photofeed.feed import FeedConfig
from photofeed.ids import EPOCH_MS, MAX_SEQ, SnowflakeIds, id_shard, id_time_ms
from photofeed.media import decode_image
from photofeed.service import ApiError, Config, PhotoService
from photofeed.sharding import ShardMap, hash_mod_n_moved_fraction

T0 = EPOCH_MS + 30 * 86_400_000 + 19 * 3_600_000


def _svc(start: int = T0, **kw) -> tuple[PhotoService, FakeClock]:
    clock = FakeClock(start)
    feed = kw.pop("feed", FeedConfig())
    return PhotoService(clock, Config(feed=feed, **kw)), clock


def _err(fn) -> str:
    try:
        fn()
    except ApiError as e:
        return f"{e.status} {e.code}"
    return "ok"


# ---------------------------------------------------------------------------
# 1. upload pipeline
# ---------------------------------------------------------------------------
def upload_pipeline() -> dict:
    """From a phone photo to three variants, with every failure the pipeline must survive."""
    svc, clock = _svc()
    alice, bob, carol = (svc.create_user(n).user_id for n in ("alice", "bob", "carol"))
    svc.follow(bob, alice)
    photo = sample_photo("sunset", 3024, 4032, orientation=1)
    url = svc.request_upload(alice, len(photo))
    path, q = parse_signed(url["url"])
    refused = {
        "tampered signature": _err(lambda: svc.put_blob(path, int(q["expires"]), int(q["max"]), "0" * 32, photo)),
        "bigger than signed": _err(lambda: svc.put_blob(path, int(q["expires"]), int(q["max"]), q["sig"],
                                                        photo + b"x" * 10)),
        "max raised in the URL": _err(lambda: svc.put_blob(path, int(q["expires"]), int(q["max"]) * 2, q["sig"],
                                                           photo)),
    }
    svc.put_blob(path, int(q["expires"]), int(q["max"]), q["sig"], photo)
    late = svc.request_upload(alice, len(photo))
    lpath, lq = parse_signed(late["url"])
    clock.advance(16 * 60_000)
    refused["used after 16 minutes"] = _err(lambda: svc.put_blob(lpath, int(lq["expires"]), int(lq["max"]),
                                                                 lq["sig"], photo))
    view, created = svc.create_post(alice, url["upload_id"], "golden hour", "key-1")
    retry, created_again = svc.create_post(alice, url["upload_id"], "golden hour", "key-1")
    jobs_after_retry = svc.media_q.stats["enqueued"]
    pid = int(view["post_id"])
    before = {"author_sees": [p["status"] for p in svc.read_feed(alice)[0]["posts"]],
              "follower_sees": len(svc.read_feed(bob)[0]["posts"])}
    jobs = svc.process_pending()
    row = svc.posts.media[svc.posts.get(pid).media_hash]
    variant = decode_image(svc.store.get(f"media/{row.content_hash}/feed"))
    after = {"author_sees": [p["status"] for p in svc.read_feed(alice)[0]["posts"]],
             "follower_sees": len(svc.read_feed(bob)[0]["posts"])}

    # dedupe: the same pixels from carol, with other metadata
    dup = post_photo(svc, carol, sample_photo("sunset", 3024, 4032, gps="40.7128,-74.0060"), "same sunset")
    variants_before = svc.stats["variants_written"]
    svc.process_pending()
    dedupe = {"same_content_hash": svc.posts.get(dup).media_hash == row.content_hash,
              "variants_written_for_duplicate": svc.stats["variants_written"] - variants_before,
              "refs": len(row.refs)}

    # transient failures: two timeouts, then success
    flaky = post_photo(svc, alice, sample_photo("flaky"))
    svc.faults["media_fail"][svc.posts.get(flaky).upload_id] = 2
    attempts = []
    t_first = clock.now_ms()
    for _ in range(6):
        svc.process_pending()
        p = svc.posts.get(flaky)
        attempts.append({"after_ms": clock.now_ms() - t_first, "status": p.status})
        if p.status != "processing":
            break
        clock.set(svc.media_q.next_visible_at())
    # a worker dies after writing two variants: no ack, the lease expires, another worker finishes
    crash = post_photo(svc, alice, sample_photo("crash"))
    svc.faults["media_crash_after"][svc.posts.get(crash).upload_id] = 2
    w0 = svc.stats["variants_written"]
    first = svc.process_pending()
    clock.advance(svc.cfg.visibility_ms)
    second = svc.process_pending()
    # a corrupt upload: a permanent error goes straight to the dead-letter queue
    bad = upload(svc, alice, b"not an image at all")
    bad_view, _ = svc.create_post(alice, bad, "broken")
    svc.process_pending()
    return {
        "upload_url": {"path_prefix": "/uploads/", "expires_in_min": (url["expires_ms"] - T0) // 60_000,
                       "signed_fields": ["method", "path", "expires", "max size"]},
        "refused": refused,
        "create_post": {"status": view["status"], "created": created, "retry_same_post": retry["post_id"] == view[
            "post_id"], "retry_created": created_again, "media_jobs_enqueued": jobs_after_retry},
        "before_processing": before, "jobs": jobs, "after_processing": after,
        "variants": {n: v for n, v in row.variants.items()},
        "original": {"width": row.width, "height": row.height, "stored_bytes": svc.store.size(
            f"originals/{row.content_hash}")},
        "metadata_in_variant": variant.metadata, "upload_object_deleted": not svc.store.exists(
            f"uploads/{url['upload_id']}"),
        "dedupe": dedupe,
        "transient_failures": attempts,
        "worker_crash": {"first_pass": first, "after_lease_expired": second,
                         "variant_writes": svc.stats["variants_written"] - w0,
                         "variant_objects": len(svc.store.keys(f"media/{svc.posts.get(crash).media_hash}/")),
                         "status": svc.posts.get(crash).status},
        "corrupt": {"status": svc.posts.get(int(bad_view["post_id"])).status,
                    "error": svc.posts.get(int(bad_view["post_id"])).error,
                    "dead_letters": len(svc.media_q.dead), "retries": svc.media_q.dead[-1].attempts - 1},
        "queue": svc.media_q.stats,
    }


# ---------------------------------------------------------------------------
# 2. fan-out strategies
# ---------------------------------------------------------------------------
def _network(strategy: str, threshold: int = 1_000) -> tuple[PhotoService, FakeClock, list[int], int]:
    svc, clock = _svc(feed=FeedConfig(strategy=strategy, threshold=threshold))
    rng = random.Random(3)
    users = [svc.create_user(f"u{i:04d}").user_id for i in range(1_500)]
    star = svc.create_user("star").user_id
    for u in users[:1_200]:
        svc.follow(u, star)
    for u in users:
        for v in rng.sample(users[:60], 15):  # 60 active posters
            if v != u:
                svc.follow(u, v)
    return svc, clock, users, star


def fanout_strategies() -> dict:
    """The same posts and readers under push, pull and hybrid."""
    out = {}
    feeds = {}
    for strategy in ("push", "pull", "hybrid"):
        svc, clock, users, star = _network(strategy)
        rng = random.Random(5)
        for i in range(60):
            clock.advance(60_000)
            post_photo(svc, users[i], sample_photo(f"p{i}"))
            svc.process_pending()
        writes_normal = svc.feed.stats["fanout_writes"]
        clock.advance(60_000)
        post_photo(svc, star, sample_photo("star-post"))
        svc.process_pending()
        writes_star = svc.feed.stats["fanout_writes"] - writes_normal
        readers = rng.sample(users, 200)
        pulled, cands, seen = [], [], {}
        for v in readers:
            page, st = svc.read_feed(v, 50)
            pulled.append(st.timelines_pulled)
            cands.append(st.candidates)
            seen[svc.graph.get(v).username] = sorted(svc.posts.get(int(p["post_id"])).caption + p["username"]
                                                     for p in page["posts"])
        feeds[strategy] = seen
        out[strategy] = {
            "writes_per_normal_post": round(writes_normal / 60, 1), "writes_for_star_post": writes_star,
            "star_followers": svc.graph.follower_count(star), "star_delivery": svc.posts.get(
                svc.posts.recent(star, 1)[0]).delivery,
            "timelines_pulled_per_read": round(sum(pulled) / len(pulled), 2),
            "candidates_per_read": round(sum(cands) / len(cands), 1),
            "feed_cache_entries": svc.cache.entries(), "feed_cache_bytes": svc.cache.memory_bytes(),
        }
    out["same_feeds"] = feeds["push"] == feeds["pull"] == feeds["hybrid"]

    # hysteresis: enter pull above 1,000 followers, leave below 800; old pulled posts stay visible
    svc, clock, users, star = _network("hybrid")
    post_photo(svc, star, sample_photo("while-famous"))
    svc.process_pending()
    modes = []
    for keep in (1_200, 900, 750):
        for u in users[keep:1_200]:
            svc.graph.unfollow(u, star)
        clock.advance(60_000)
        pid = post_photo(svc, star, sample_photo(f"at-{keep}"))
        svc.process_pending()
        modes.append({"followers": svc.graph.follower_count(star), "delivery": svc.posts.get(pid).delivery})
    page, _ = svc.read_feed(users[0], 50)
    captions = [svc.posts.get(int(p["post_id"])).caption for p in page["posts"] if p["username"] == "star"]
    out["hysteresis"] = {"modes": modes, "star_posts_seen_by_a_follower": len(captions)}
    return out


# ---------------------------------------------------------------------------
# 3. ranking and pagination
# ---------------------------------------------------------------------------
def ranking_pagination() -> dict:
    """Scores, a stable cursor while the feed changes, the offset bug, the new-posts count."""
    svc, clock = _svc(T0 - 13 * 3_600_000)
    viewer = svc.create_user("viewer").user_id
    authors = [svc.create_user(f"friend{i}").user_id for i in range(5)]
    fans = [svc.create_user(f"fan{i}").user_id for i in range(40)]
    for a in authors:
        svc.follow(viewer, a)
        for f in fans:
            svc.follow(f, a)
    clock.set(T0 - 12 * 3_600_000)
    pids = []
    for i in range(30):  # one post every 24 minutes for 12 hours
        clock.advance(24 * 60_000)
        pids.append(post_photo(svc, authors[i % 5], sample_photo(f"r{i}"), f"post {i}"))
        svc.process_pending()
    clock.set(T0)
    for p in pids[1::5]:
        svc.like(viewer, p)  # the viewer liked all six posts of friend1 ...
    for i in range(4):
        svc.comment(viewer, pids[21], f"so good {i}")  # ... and commented on one four times (affinity 10)
    for f in fans:
        svc.like(f, pids[22])  # a post from 3 hours ago that 40 people liked (engagement)
    svc.aggregate_counters()
    page, _ = svc.read_feed(viewer, 5)
    top = []
    for p in page["posts"]:
        post = svc.posts.get(int(p["post_id"]))
        top.append({"caption": post.caption, "author": p["username"], "age_min": (T0 - post.created_ms) // 60_000,
                    "likes": p["like_count"], "comments": post.comment_count,
                    "affinity": svc.feed.interactions.get((viewer, post.author_id), 0),
                    "score": svc.feed.score(viewer, post, T0)})
    # scroll: page 1, then 3 new posts and a burst of likes on later posts, then the rest of the pages
    clock.advance(30_000)
    seen = [int(p["post_id"]) for p in page["posts"]]
    watermark = int(page["watermark"])
    for i in range(3):
        post_photo(svc, authors[i], sample_photo(f"new{i}"), f"new {i}")
    svc.process_pending()
    for f in fans[:30]:
        svc.like(f, pids[5])
    svc.aggregate_counters()
    cursor, pages = page["next_cursor"], 1
    while cursor:
        nxt, _ = svc.read_feed(viewer, 5, cursor)
        seen += [int(p["post_id"]) for p in nxt["posts"]]
        cursor, pages = nxt["next_cursor"], pages + 1
    stable = {"pages": pages, "returned": len(seen), "distinct": len(set(seen)),
              "missing": len(set(pids) - set(seen)), "new_posts_pill": svc.new_posts(viewer, watermark)["new_posts"]}

    # the offset bug on a fresh copy of the same story
    svc2, clock2 = _svc(T0 - 13 * 3_600_000)
    v2 = svc2.create_user("viewer").user_id
    a2 = [svc2.create_user(f"friend{i}").user_id for i in range(5)]
    f2 = [svc2.create_user(f"fan{i}").user_id for i in range(40)]
    for a in a2:
        svc2.follow(v2, a)
        for f in f2:
            svc2.follow(f, a)
    clock2.set(T0 - 12 * 3_600_000)
    p2 = []
    for i in range(30):
        clock2.advance(24 * 60_000)
        p2.append(post_photo(svc2, a2[i % 5], sample_photo(f"r{i}"), f"post {i}"))
        svc2.process_pending()
    clock2.set(T0)
    got = svc2.feed.naive_offset_page(v2, 0, 5)
    for i in range(3):
        post_photo(svc2, a2[i], sample_photo(f"new{i}"), f"new {i}")
    svc2.process_pending()
    for f in f2[:30]:
        svc2.like(f, p2[5])
    svc2.aggregate_counters()
    for off in range(5, 35, 5):
        got += svc2.feed.naive_offset_page(v2, off, 5)
    naive = {"returned": len(got), "duplicates": len(got) - len(set(got)),
             "missing_older_posts": len(set(p2) - set(got))}
    clock.advance(16 * 60_000)
    expired = _err(lambda: svc.read_feed(viewer, 5, page["next_cursor"]))
    return {"weights": {"recency": svc.cfg.feed.w_recency, "affinity": svc.cfg.feed.w_affinity,
                        "engagement": svc.cfg.feed.w_engagement, "half_life_h": svc.cfg.feed.half_life_ms // 3_600_000},
            "top5": top, "session_cursor": stable, "offset_pagination": naive, "cursor_after_16_min": expired}


# ---------------------------------------------------------------------------
# 4. likes at scale
# ---------------------------------------------------------------------------
def likes_at_scale() -> dict:
    """A hot post, aggregation, read your own like, reordering, drift and display."""
    svc, clock = _svc()
    star = svc.create_user("star").user_id
    fans = [svc.create_user(f"fan{i:04d}").user_id for i in range(1_200)]
    for f in fans:
        svc.follow(f, star)
    pid = post_photo(svc, star, sample_photo("viral"))
    svc.process_pending()
    split_at = None
    for i, f in enumerate(fans):  # 1,200 likes in 2.4 s
        if i % 2 == 0:
            clock.advance(4)
        svc.like(f, pid)
        if split_at is None and svc.counters.shard_count(pid) > 1:
            split_at = {"like_number": i + 1, "after_ms": clock.now_ms() - T0}
    rows = svc.counters._shards[pid]  # noqa: SLF001 - shown in the example on purpose
    before_agg = {"exact": svc.counters.exact(pid), "cached": svc.counters.cached(pid),
                  "fan0_sees": svc.get_post(fans[0], pid)["like_count"],
                  "star_sees": svc.get_post(star, pid)["like_count"]}
    agg = svc.aggregate_counters()
    after_agg = {"cached": svc.counters.cached(pid), "display": svc.get_post(star, pid)["like_count_display"]}
    retry = svc.like(fans[0], pid)

    # like then unlike, delivered in the opposite order
    races = {}
    for versioned in (False, True):
        s2, _ = _svc(versioned_likes=versioned)
        a, b = s2.create_user("a").user_id, s2.create_user("b").user_id
        s2.follow(b, a)
        p = post_photo(s2, a, sample_photo("race"))
        s2.process_pending()
        s2.like(b, p, liked=False, seq=2)  # the unlike (sent second) arrives first
        s2.like(b, p, liked=True, seq=1)  # the like (sent first) arrives late
        s2.aggregate_counters()
        races["versioned" if versioned else "last_arrival_wins"] = {
            "liked": s2.likes.liked(p, b), "count": s2.counters.cached(p), "user_intent": "unliked"}

    # counter writes lost (a crash between the like row and the counter): recount repairs
    s3, _ = _svc()
    a = s3.create_user("a").user_id
    others = [s3.create_user(f"o{i}").user_id for i in range(10)]
    for o in others:
        s3.follow(o, a)
    p = post_photo(s3, a, sample_photo("drift"))
    s3.process_pending()
    s3.faults["lose_counter_writes"]["remaining"] = 3
    for o in others:
        s3.like(o, p)
    s3.aggregate_counters()
    drift = {"rows": s3.likes.count(p), "counter_before": s3.counters.cached(p)}
    drift["repaired"] = s3.reconcile_counters()["posts_fixed"]
    drift["counter_after"] = s3.counters.cached(p)
    return {"hot_post": {"likes": len(fans), "split_at": split_at, "rows_after_split": len(rows),
                         "row_values": rows, "hot_threshold_per_s": svc.cfg.hot_rate_per_s},
            "before_aggregation": before_agg, "aggregation": agg, "after_aggregation": after_agg,
            "double_like": {"result": retry["result"], "count": retry["like_count"]},
            "reordered_like_unlike": races, "drift": drift,
            "display": {str(n): approx_display(n) for n in (999, 1_000, 1_234, 1_999, 12_345, 999_999, 1_234_567,
                                                            2_000_000_000)}}


# ---------------------------------------------------------------------------
# 5. privacy and delivery
# ---------------------------------------------------------------------------
def _block_leak(filter_on_read: bool) -> dict:
    svc, _ = _svc(feed=FeedConfig(filter_on_read=filter_on_read))
    alice, bob = svc.create_user("alice").user_id, svc.create_user("bob").user_id
    svc.follow(bob, alice)
    post_photo(svc, alice, sample_photo("private moment"))
    svc.process_pending()
    before = len(svc.read_feed(bob)[0]["posts"])
    svc.block(alice, bob)
    return {"bob_sees_before_block": before, "bob_sees_after_block": len(svc.read_feed(bob)[0]["posts"]),
            "id_still_in_bob_cache": len(svc.cache.get(bob) or [])}


def privacy_and_delivery() -> dict:
    """Read-time privacy, deletes, signed URLs, the CDN key and story expiry."""
    out = {"block_after_fanout": {"cache_trusted": _block_leak(False), "checked_at_read": _block_leak(True)}}
    svc, clock = _svc()
    dave, erin, frank = (svc.create_user(n, private=(n == "dave")).user_id for n in ("dave", "erin", "frank"))
    pid = post_photo(svc, dave, sample_photo("dave-1"))
    svc.process_pending()
    req = svc.follow(erin, dave)["status"]
    priv = {"follow": req, "erin_feed_while_pending": len(svc.read_feed(erin)[0]["posts"]),
            "erin_get_post": _err(lambda: svc.get_post(erin, pid))}
    priv["approve_backfilled"] = svc.approve(dave, erin)["backfilled"]
    priv["erin_feed_after_approve"] = len(svc.read_feed(erin)[0]["posts"])
    svc.unfollow(erin, dave)
    priv["erin_feed_after_unfollow"] = len(svc.read_feed(erin)[0]["posts"])
    out["private_account"] = priv

    # delete: the edge had the photo cached; purge makes the next request a miss and then a 404
    svc.follow(frank, erin)
    gone = post_photo(svc, erin, sample_photo("regret"))
    svc.process_pending()
    url = svc.get_post(frank, gone)["media"]["feed"]
    path, q = parse_signed(url)
    first = svc.media_get(path, int(q["expires"]), q["sig"], "frank")[2]
    second = svc.media_get(path, int(q["expires"]), q["sig"], "frank")[2]
    deleted = svc.delete_post(erin, gone)
    after = svc.media_get(path, int(q["expires"]), q["sig"], "frank")
    out["delete"] = {"edge_before": [first, second], "purged_entries": deleted["edge_entries_purged"],
                     "same_url_after_delete": after[0], "frank_feed": len(svc.read_feed(frank)[0]["posts"]),
                     "frank_get_post": _err(lambda: svc.get_post(frank, gone))}
    keep = post_photo(svc, dave, sample_photo("dave-2"))
    svc.process_pending()
    kurl = svc.get_post(dave, keep)["media"]["thumb"]
    kpath, kq = parse_signed(kurl)
    out["signed_urls"] = {
        "valid": svc.media_get(kpath, int(kq["expires"]), kq["sig"])[0],
        "other_variant_same_sig": svc.media_get(kpath.replace("thumb", "full"), int(kq["expires"]), kq["sig"])[0],
        "expiry_extended": svc.media_get(kpath, int(kq["expires"]) + 3_600_000, kq["sig"])[0],
        "expires_in_min": (int(kq["expires"]) - clock.now_ms()) // 60_000,
    }
    clock.advance(3 * 3_600_000)
    out["signed_urls"]["after_3_hours"] = svc.media_get(kpath, int(kq["expires"]), kq["sig"])[0]

    # CDN hit ratio: 300 viewers, 40 popular photos (Zipf), requests spread over 10 minutes
    ratios = {}
    for label, bucket, keyq in (("url with per-request expiry, cache key = full URL", 0, True),
                                ("bucketed expiry, cache key = full URL", 600_000, True),
                                ("cache key = path, signature checked at the edge", 600_000, False)):
        s, c = _svc(url_bucket_ms=bucket, cdn_key_includes_query=keyq)
        owner = s.create_user("owner").user_id
        photos = [post_photo(s, owner, sample_photo(f"z{i}")) for i in range(40)]
        s.process_pending()
        rng = random.Random(9)
        weights = [1 / (i + 1) for i in range(40)]
        c.set(T0 + 1)
        for n in range(3_000):
            c.advance(200)
            p = rng.choices(photos, weights)[0]
            u = s.media_urls(s.posts.get(p).media_hash)["feed"]
            up, uq = parse_signed(u)
            s.media_get(up, int(uq["expires"]), uq["sig"], f"viewer{rng.randrange(300)}")
        ratios[label] = {"hit_ratio": round(s.cdn.hit_ratio(), 3), "origin_fetches": s.cdn.origin_fetches}
    out["cdn_cache_key"] = ratios

    # stories: 24 h, a sweeper that lags 30 minutes
    stories = {}
    for check in (False, True):
        s, c = _svc(stories_check_on_read=check)
        a, b = s.create_user("a").user_id, s.create_user("b").user_id
        s.follow(b, a)
        s.add_story(a, upload(s, a, sample_photo("story")))
        seen = {}
        for label, at in (("23h59m", 23 * 3_600_000 + 59 * 60_000), ("24h01m", 24 * 3_600_000 + 60_000),
                          ("24h30m after sweep", 24 * 3_600_000 + 30 * 60_000)):
            c.set(T0 + at)
            if "sweep" in label:
                seen["swept"] = s.sweep_stories()
            seen[label] = len(s.stories_for(b))
        stories["checked_at_read" if check else "sweeper_only"] = seen
    out["stories"] = stories
    return out


# ---------------------------------------------------------------------------
# 6. partitioning
# ---------------------------------------------------------------------------
def partitioning() -> dict:
    """Logical shards, adding a node, routing by id, skew, the follow relay and the id generator."""
    svc, clock = _svc()
    rng = random.Random(4)
    users = [svc.create_user(f"user{i:05d}").user_id for i in range(3_000)]
    star = svc.create_user("star").user_id
    for u in users:
        for v in rng.sample(users, 10):
            if v != u:
                svc.graph.follow(u, v)
        if rng.random() < 0.6:
            svc.graph.follow(u, star)
    rows = svc.rows_per_logical()
    total = sum(rows.values())
    counts = sorted(rows.values())
    plan = svc.rebalance(add_node="db-4")
    names = [svc.graph.get(u).username for u in users]
    pid = post_photo(svc, users[7], sample_photo("route-me"))
    routing = {"post_shard": id_shard(pid), "author_shard": id_shard(users[7]),
               "node": svc.shard_map.node_of(id_shard(pid)), "id_time_matches": id_time_ms(pid) == clock.now_ms()}
    star_rows = rows[id_shard(star)]

    # a node whose fair share is smaller than the celebrity's logical shard
    small = ShardMap(16, [f"n{i}" for i in range(8)])
    weights = {i: 10.0 for i in range(16)}
    weights[3] = 120.0
    skew = small.rebalance(weights)

    # cross-shard follow with the relay down
    s2, c2 = _svc()
    a, b = s2.create_user("ann").user_id, s2.create_user("ben").user_id
    s2.graph.relay_down = True
    s2.follow(b, a)
    p1 = post_photo(s2, a, sample_photo("relay-1"))
    s2.process_pending()
    during = {"ben_follows_ann": s2.graph.follows(b, a), "ann_followers": s2.graph.follower_count(a),
              "outbox": s2.graph.outbox_depth(), "ben_feed": len(s2.read_feed(b)[0]["posts"])}
    s2.graph.relay_down = False
    relayed = s2.relay_follows()
    p2 = post_photo(s2, a, sample_photo("relay-2"))
    s2.process_pending()
    ben_feed = {int(p["post_id"]) for p in s2.read_feed(b)[0]["posts"]}
    relay = {"during_outage": during, "relayed": relayed, "post_during_outage_in_feed": p1 in ben_feed,
             "post_after_in_feed": p2 in ben_feed}

    # the id generator when the clock steps back and when 512 ids are asked for in one millisecond
    c3 = FakeClock(T0)
    gen = SnowflakeIds(c3)
    ids = [gen.next_id(5) for _ in range(3)]
    c3.set_back(1_000)
    ids += [gen.next_id(5) for _ in range(3)]
    burst = [gen.next_id(9) for _ in range(MAX_SEQ + 2)]
    return {
        "logical_shards": svc.shard_map.logical, "nodes_before": 4, "rows": total,
        "rows_per_logical": {"min": counts[0], "median": counts[len(counts) // 2], "max": counts[-1]},
        "star_logical_shard_rows": star_rows,
        "add_node": {"moved_shards": plan["moved_shards"], "moved_rows_fraction": round(
            plan["moved_weight_fraction"], 3), "max_over_mean_before": round(plan["max_over_mean_before"], 3),
            "max_over_mean_after": round(plan["max_over_mean_after"], 3), "map_version": svc.shard_map.version},
        "hash_mod_n_moved_fraction_4_to_5": round(hash_mod_n_moved_fraction(names, 4, 5), 3),
        "routing": routing,
        "hot_logical_shard": {"weights": "15 shards of 10, one of 120, on 8 nodes", "too_big": skew["too_big"],
                              "max_over_mean_after": round(skew["max_over_mean_after"], 2)},
        "follow_relay": relay,
        "ids": {"monotonic_after_clock_step_back": all(x < y for x, y in zip(ids, ids[1:])),
                "clock_backwards_seen": gen.clock_backwards, "burst_ids": len(burst),
                "burst_monotonic": all(x < y for x, y in zip(burst, burst[1:])),
                "borrowed_ms": gen.borrowed_ms, "bits": "41 time | 13 logical shard | 9 sequence"},
    }
