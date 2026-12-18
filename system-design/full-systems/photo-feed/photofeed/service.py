"""The photo-sharing service: users, uploads, posts, likes, comments, feeds, stories and media.

One process stands in for several services (user, upload, post, like,
comment, feed, story and media services in the architecture diagram); each
area keeps its own store and its own partition key, and they talk through
the two queues (``media`` for processing, ``fanout`` for delivery) exactly as
separate services would. A single lock keeps the in-memory stores
consistent under the threaded HTTP server.

Upload and post flow:

1. ``request_upload``: the API signs a ``PUT`` URL for ``/uploads/<id>``
   (15 minutes, maximum size in the signature).
2. The client ``PUT``s the bytes straight to object storage
   (``put_blob``), which checks the signature, expiry and size.
3. ``create_post``: a Snowflake post id, state ``processing`` (visible to
   the author at once), an idempotency key against client retries, and a job
   on the ``media`` queue.
4. A media worker decodes, hashes the content (dedupe), writes the three
   variants with metadata stripped, marks the post ``ready`` and enqueues a
   fan-out job (or records a pull post for a celebrity).
5. A fan-out worker pushes the id into followers' feed caches, page by page
   with a checkpoint.

Errors raised to callers are :class:`ApiError` with an HTTP status.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import itertools
import logging
import re
import threading
from dataclasses import dataclass, field

from photofeed.clock import Clock
from photofeed.counters import LikeStore, ShardedCounters, approx_display
from photofeed.feed import CursorExpired, FeedCache, FeedConfig, FeedService, ReadStats
from photofeed.graph import SocialGraph, User
from photofeed.ids import SnowflakeIds, id_shard
from photofeed.media import VARIANTS, Cdn, CorruptImage, ObjectStore, Signer, content_hash, decode_image, \
    encode_image, make_variant, modelled_bytes
from photofeed.metrics import Registry, log_event
from photofeed.pipeline import Job, JobQueue
from photofeed.posts import Comment, MediaRow, Post, PostStore
from photofeed.sharding import ShardMap
from photofeed.stories import DAY_MS, StoryStore

LOGGER = logging.getLogger("photofeed")

_USERNAME = re.compile(r"^[a-z0-9_.]{1,30}$")
MAX_CAPTION = 2_200
MAX_COMMENT = 1_000


class ApiError(Exception):
    """An error with an HTTP status and a stable code."""

    def __init__(self, status: int, code: str, message: str = "") -> None:
        """``status`` is the HTTP status; ``code`` the machine-readable error."""
        super().__init__(message or code)
        self.status = status
        self.code = code
        self.message = message or code


class WorkerCrash(RuntimeError):
    """A simulated worker crash (the job is not acked; its lease expires)."""


@dataclass
class Config:
    """Every knob of the service; defaults are what ``make run`` serves."""

    logical_shards: int = 256
    nodes: tuple[str, ...] = ("db-0", "db-1", "db-2", "db-3")
    feed: FeedConfig = field(default_factory=FeedConfig)
    feed_cap: int = 500
    max_upload_bytes: int = 50_000_000
    upload_url_ttl_ms: int = 15 * 60_000
    media_url_ttl_ms: int = 3_600_000
    url_bucket_ms: int = 600_000
    cdn_edges: tuple[str, ...] = ("edge-a", "edge-b")
    cdn_capacity_bytes: int = 256_000_000
    cdn_key_includes_query: bool = False
    visibility_ms: int = 30_000
    max_attempts: int = 4
    base_backoff_ms: int = 1_000
    max_backoff_ms: int = 60_000
    counter_sharding: bool = True
    hot_rate_per_s: int = 50  # below what one row can take (125/s at 8 ms), so the split comes first
    hot_shards: int = 16
    aggregate_interval_ms: int = 5_000
    versioned_likes: bool = True
    story_ttl_ms: int = DAY_MS
    stories_check_on_read: bool = True
    seed: int = 7
    secret: bytes = b"lesson-secret-rotate-me"


class PhotoService:
    """The whole system in one process. Every public method takes the service lock."""

    def __init__(self, clock: Clock, config: Config | None = None) -> None:
        """Build every store on ``clock`` (a ``FakeClock`` in tests)."""
        self.clock = clock
        self.cfg = config or Config()
        self.shard_map = ShardMap(self.cfg.logical_shards, self.cfg.nodes)
        self.ids = SnowflakeIds(clock)
        self.graph = SocialGraph()
        self.posts = PostStore()
        self.store = ObjectStore()
        self.signer = Signer(self.cfg.secret)
        self.cdn = Cdn(self.store, self.signer, self.cfg.cdn_edges, self.cfg.cdn_capacity_bytes,
                       self.cfg.media_url_ttl_ms, self.cfg.url_bucket_ms, self.cfg.cdn_key_includes_query)
        self.likes = LikeStore(self.cfg.versioned_likes)
        self.counters = ShardedCounters(clock, 1, self.cfg.hot_shards, self.cfg.hot_rate_per_s,
                                        self.cfg.aggregate_interval_ms, self.cfg.counter_sharding)
        self.cache = FeedCache(self.cfg.feed_cap)
        self.feed = FeedService(clock, self.graph, self.posts, self.counters, self.cache, self.cfg.feed)
        self.graph.on_follow_applied = self.feed.backfill
        self.stories = StoryStore(self.cfg.story_ttl_ms, self.cfg.stories_check_on_read)
        self.media_q = JobQueue(clock, "media", self.cfg.visibility_ms, self.cfg.max_attempts,
                                self.cfg.base_backoff_ms, self.cfg.max_backoff_ms, self.cfg.seed)
        self.fanout_q = JobQueue(clock, "fanout", self.cfg.visibility_ms, self.cfg.max_attempts,
                                 self.cfg.base_backoff_ms, self.cfg.max_backoff_ms, self.cfg.seed + 1)
        self.uploads: dict[str, dict] = {}
        self.ready_ms: dict[int, int] = {}
        self.faults: dict[str, dict] = {"media_fail": {}, "media_crash_after": {}, "fanout_crash_after": {},
                                        "lose_counter_writes": {"remaining": 0}}
        self._like_seq = itertools.count(1)
        self._lock = threading.RLock()
        self.stats = {"media_deduped": 0, "variants_written": 0, "purged_paths": 0, "counter_drift_fixed": 0}
        self._build_metrics()

    # -- metrics ----------------------------------------------------------------------
    def _build_metrics(self) -> None:
        r = self.registry = Registry()
        self.m_requests = r.counter("http_requests_total", "HTTP requests by route and status",
                                    ("method", "route", "status"))
        self.m_http_latency = r.histogram("http_request_duration_seconds", "Server time per request", ("route",))
        self.m_uploads = r.counter("photo_uploads_total", "Upload URLs issued and blobs stored or refused",
                                   ("result",))
        self.m_posts = r.counter("photo_posts_total", "Posts by lifecycle step", ("result",))
        self.m_jobs = r.counter("media_jobs_total", "Processing and fan-out job outcomes", ("queue", "result"))
        self.m_processing = r.histogram("post_processing_seconds", "Post created to ready (processing state)")
        self.m_fanout_lag = r.histogram("fanout_lag_seconds", "Post ready to the last follower's feed written")
        self.m_fanout_writes = r.counter("fanout_writes_total", "Feed cache writes made by fan-out on write")
        self.m_feed_reads = r.counter("feed_reads_total", "Feed reads by path", ("path",))
        self.m_feed_served = r.counter("feed_posts_served_total", "Posts returned in feed pages")
        self.m_feed_filtered = r.counter("feed_filtered_total", "Cached ids dropped by the read-time privacy filter")
        self.m_timelines = r.counter("feed_timelines_pulled_total", "Author timelines read at feed time (pull)")
        self.m_likes = r.counter("likes_total", "Like and unlike intents by result", ("result",))
        self.m_comments = r.counter("comments_total", "Comments created")
        self.m_cdn = r.counter("cdn_requests_total", "Media requests at the edges", ("result",))
        r.gauge("queue_depth", "Jobs pending per queue", ("queue",),
                fn=lambda: {"media": self.media_q.depth(), "fanout": self.fanout_q.depth()})
        r.gauge("dead_letter_jobs", "Jobs in the dead-letter queues",
                fn=lambda: len(self.media_q.dead) + len(self.fanout_q.dead))
        r.gauge("feed_cache_entries", "Post ids held in feed caches", fn=self.cache.entries)
        r.gauge("feed_cache_memory_bytes", "Estimated feed cache memory", fn=self.cache.memory_bytes)
        r.gauge("feed_sessions", "Ranked feed sessions held for pagination", fn=lambda: len(self.feed.sessions))
        r.gauge("cdn_hit_ratio", "Edge hits / requests since start", fn=self.cdn.hit_ratio)
        r.gauge("follow_outbox_depth", "Cross-shard follower-list writes not applied yet",
                fn=self.graph.outbox_depth)
        r.gauge("hot_posts", "Posts whose like counter was split into shards",
                fn=lambda: len(self.counters.hot_posts))
        r.gauge("stories_stored", "Stories stored, expired ones not yet swept included", fn=self.stories.count)
        r.gauge("objects_stored_bytes", "Modelled bytes in object storage by prefix", ("prefix",),
                fn=lambda: {p: self.store.modelled_total(p + "/") for p in ("uploads", "originals", "media")})

    # -- helpers ----------------------------------------------------------------------
    def _user(self, user_id: int) -> User:
        u = self.graph.get(user_id)
        if u is None:
            raise ApiError(404, "unknown_user", f"no user {user_id}")
        return u

    def _post(self, post_id: int) -> Post:
        p = self.posts.get(post_id)
        if p is None or p.deleted:
            raise ApiError(404, "unknown_post")
        return p

    def _can_see_post(self, viewer: int, p: Post) -> bool:
        if p.deleted:
            return False
        if p.author_id == viewer:
            return True
        return p.status == "ready" and self.graph.can_view(viewer, p.author_id)

    def media_urls(self, chash: str) -> dict[str, str]:
        """Signed CDN URLs of every variant (bucketed expiry)."""
        now = self.clock.now_ms()
        return {name: self.cdn.signed_url(Cdn.path_for(chash, name), now) for name in VARIANTS}

    def post_view(self, viewer: int, p: Post, full: bool = True) -> dict:
        """JSON form of a post for ``viewer``."""
        author = self.graph.get(p.author_id)
        likes = self.counters.cached(p.post_id, viewer)
        out = {"post_id": str(p.post_id), "author_id": str(p.author_id),
               "username": author.username if author else "", "caption": p.caption, "status": p.status,
               "created_ms": p.created_ms, "like_count": likes, "like_count_display": approx_display(likes),
               "comment_count": p.comment_count}
        if p.status == "ready":
            urls = self.media_urls(p.media_hash)
            out["media"] = urls if full else {"thumb": urls["thumb"], "feed": urls["feed"]}
        if full:
            out["liked_by_viewer"] = self.likes.liked(p.post_id, viewer)
        return out

    # -- users and graph ----------------------------------------------------------------
    def create_user(self, username: str, private: bool = False, rid: str | None = None) -> User:
        """A new user on the logical shard chosen by a stable hash of the username."""
        if not isinstance(username, str) or not _USERNAME.match(username):
            raise ApiError(400, "bad_username", "lowercase letters, digits, _ and . (1 to 30)")
        with self._lock:
            if username in self.graph.by_name:
                raise ApiError(409, "username_taken")
            user = User(self.ids.next_id(self.shard_map.logical_for(username)), username, bool(private),
                        self.clock.now_ms())
            self.graph.add_user(user)
            self.cache.warm(user.user_id)  # a new user's (empty) feed is warm, so fan-out reaches it
            log_event(LOGGER, "user_created", rid, user_id=user.user_id, shard=id_shard(user.user_id))
            return user

    def follow(self, follower: int, followee: int, rid: str | None = None) -> dict:
        """Follow (or request to follow a private account); backfills recent posts."""
        with self._lock:
            self._user(follower), self._user(followee)
            inserted = self.cache.inserts
            status = self.graph.follow(follower, followee)  # the relay backfills the new follower's feed
            if status == "blocked":
                raise ApiError(403, "blocked")
            if status == "self":
                raise ApiError(400, "cannot_follow_self")
            backfilled = self.cache.inserts - inserted
            log_event(LOGGER, "follow", rid, follower=follower, followee=followee, status=status)
            return {"status": status, "backfilled": backfilled}

    def approve(self, owner: int, requester: int, rid: str | None = None) -> dict:
        """A private account accepts a follow request."""
        with self._lock:
            self._user(owner), self._user(requester)
            inserted = self.cache.inserts
            if not self.graph.approve(owner, requester):
                raise ApiError(404, "no_such_request")
            return {"status": "following", "backfilled": self.cache.inserts - inserted}

    def unfollow(self, follower: int, followee: int) -> dict:
        """Remove a follow; cached ids stay but the read filter hides them at once."""
        with self._lock:
            self._user(follower), self._user(followee)
            return {"removed": self.graph.unfollow(follower, followee)}

    def block(self, blocker: int, blocked: int, rid: str | None = None) -> dict:
        """Block (both follow directions are removed); effective on the next feed page."""
        with self._lock:
            self._user(blocker), self._user(blocked)
            if blocker == blocked:
                raise ApiError(400, "cannot_block_self")
            self.graph.block(blocker, blocked)
            log_event(LOGGER, "block", rid, blocker=blocker, blocked=blocked)
            return {"blocked": True}

    def relay_follows(self) -> int:
        """Apply pending cross-shard follower rows (each new one backfills the follower's feed)."""
        with self._lock:
            return len(self.graph.relay())

    def set_private(self, user_id: int, private: bool) -> dict:
        """Switch an account to private or public."""
        with self._lock:
            self._user(user_id)
            self.graph.set_private(user_id, bool(private))
            return {"private": bool(private)}

    # -- uploads ----------------------------------------------------------------------
    def request_upload(self, user_id: int, size_bytes: int, rid: str | None = None) -> dict:
        """Sign a PUT URL for one upload (expiry and maximum size are part of the signature)."""
        with self._lock:
            self._user(user_id)
            if not isinstance(size_bytes, int) or isinstance(size_bytes, bool) or size_bytes <= 0:
                raise ApiError(400, "bad_size")
            if size_bytes > self.cfg.max_upload_bytes:
                self.m_uploads.inc(result="too_large")
                raise ApiError(413, "too_large", f"at most {self.cfg.max_upload_bytes} bytes")
            upload_id = f"up{self.ids.next_id(id_shard(user_id))}"
            path = f"/uploads/{upload_id}"
            expires = self.clock.now_ms() + self.cfg.upload_url_ttl_ms
            sig = self.signer.sign("PUT", path, expires, str(size_bytes))
            self.uploads[upload_id] = {"user": user_id, "max": size_bytes, "state": "pending", "expires": expires}
            self.m_uploads.inc(result="url_issued")
            return {"upload_id": upload_id, "method": "PUT", "expires_ms": expires,
                    "url": f"{path}?expires={expires}&max={size_bytes}&sig={sig}"}

    def put_blob(self, path: str, expires: int, max_bytes: int, sig: str, data: bytes,
                 rid: str | None = None) -> dict:
        """Object storage: accept a PUT only with a valid, unexpired signature and within the size."""
        with self._lock:
            verdict = self.signer.verify("PUT", path, expires, sig, self.clock.now_ms(), str(max_bytes))
            if verdict != "ok":
                self.m_uploads.inc(result=verdict)
                raise ApiError(403, verdict)
            if len(data) > max_bytes:
                self.m_uploads.inc(result="too_large")
                raise ApiError(413, "too_large")
            upload_id = path.rsplit("/", 1)[-1]
            up = self.uploads.get(upload_id)
            if up is None:
                raise ApiError(404, "unknown_upload")
            etag = self.store.put(path.lstrip("/"), data)
            up["state"] = "uploaded"
            self.m_uploads.inc(result="stored")
            return {"etag": etag, "bytes": len(data)}

    # -- posts --------------------------------------------------------------------------
    def create_post(self, user_id: int, upload_id: str, caption: str = "", idempotency_key: str | None = None,
                    rid: str | None = None) -> tuple[dict, bool]:
        """Create a post in ``processing`` state; returns (view, created). A retry returns the first post."""
        with self._lock:
            self._user(user_id)
            if not isinstance(caption, str) or len(caption) > MAX_CAPTION:
                raise ApiError(400, "bad_caption", f"a string of at most {MAX_CAPTION} characters")
            up = self.uploads.get(upload_id)
            if up is None or up["user"] != user_id:
                raise ApiError(404, "unknown_upload")
            first = self.posts.lookup_idempotency(user_id, idempotency_key) if idempotency_key else None
            if first is not None:  # a client retry after a lost response: the same post, no second job
                self.m_posts.inc(result="duplicate_request")
                return self.post_view(user_id, first), False
            if up["state"] != "uploaded":
                raise ApiError(409, "upload_incomplete" if up["state"] == "pending" else "upload_used")
            post = Post(self.ids.next_id(id_shard(user_id)), user_id, upload_id, caption, self.clock.now_ms())
            self.posts.insert(post, idempotency_key)
            up["state"] = "posted"
            self.media_q.put("media", {"post_id": post.post_id}, dedupe_key=str(post.post_id))
            self.m_posts.inc(result="created")
            log_event(LOGGER, "post_created", rid, post_id=post.post_id, author=user_id, upload_id=upload_id)
            return self.post_view(user_id, post), True

    def _materialize(self, upload_id: str) -> tuple[MediaRow, bool]:
        """Decode, hash, dedupe, write variants; returns (media row, deduped)."""
        data = self.store.get(f"uploads/{upload_id}")
        if data is None:
            raise CorruptImage("upload object missing")
        img = decode_image(data)
        chash = content_hash(img)
        row = self.posts.media.get(chash)
        if row is not None:
            self.stats["media_deduped"] += 1
            return row, True
        crash_after = self.faults["media_crash_after"].pop(upload_id, None)
        variants = {}
        for i, name in enumerate(VARIANTS):
            if crash_after is not None and i >= crash_after:
                raise WorkerCrash(f"worker died after {i} variants")
            obj, size, (w, h) = make_variant(img, chash, name)
            self.store.put(f"media/{chash}/{name}", obj, size)  # same key on a retry: idempotent
            self.stats["variants_written"] += 1
            variants[name] = {"width": w, "height": h, "bytes": size}
        self.store.put(f"originals/{chash}", encode_image(img.width, img.height, {}, img.pixels),
                       modelled_bytes(img.width, img.height, None))
        row = MediaRow(chash, img.width, img.height, variants)
        self.posts.media[chash] = row
        return row, False

    def _handle_media(self, job: Job, rid: str | None) -> str:
        post = self.posts.get(job.payload["post_id"])
        if post is None or post.deleted or post.status == "ready":
            self.media_q.ack(job)  # deleted meanwhile, or a redelivery after the work was done
            return "skipped"
        left = self.faults["media_fail"].get(post.upload_id, 0)
        try:
            if left:
                self.faults["media_fail"][post.upload_id] = left - 1
                raise TimeoutError("object storage read timed out")
            row, deduped = self._materialize(post.upload_id)
        except WorkerCrash:
            self.m_jobs.inc(queue="media", result="crash")
            return "crash"  # no ack: the lease expires and another worker gets the job
        except CorruptImage as e:
            self.media_q.fail(job, str(e), permanent=True)
            post.status, post.error = "failed", str(e)
            self.m_jobs.inc(queue="media", result="dead")
            self.m_posts.inc(result="failed")
            log_event(LOGGER, "post_failed", rid, post_id=post.post_id, error=str(e))
            return "dead"
        except TimeoutError as e:
            outcome = self.media_q.fail(job, str(e))
            self.m_jobs.inc(queue="media", result=outcome)
            if outcome == "dead":
                post.status, post.error = "failed", str(e)
                self.m_posts.inc(result="failed")
            return outcome
        row.refs.add(post.post_id)
        post.media_hash = row.content_hash
        post.status = "ready"
        self.store.delete(f"uploads/{post.upload_id}")
        now = self.clock.now_ms()
        self.ready_ms[post.post_id] = now
        self.m_processing.observe((now - post.created_ms) / 1000)
        self.m_posts.inc(result="deduped_media" if deduped else "ready")
        if self.feed.start_delivery(post) == "push":
            self.fanout_q.put("fanout", {"post_id": post.post_id}, dedupe_key=str(post.post_id))
        else:
            self.m_fanout_lag.observe(0.0)
        self.media_q.ack(job)
        self.m_jobs.inc(queue="media", result="ok")
        return "ok"

    def _handle_fanout(self, job: Job) -> str:
        post = self.posts.get(job.payload["post_id"])
        if post is None or post.deleted:
            self.fanout_q.ack(job)
            return "skipped"
        try:
            while True:
                crash = self.faults["fanout_crash_after"].pop(post.post_id, None)
                res = self.feed.fanout_page(post, crash)
                self.m_fanout_writes.inc(res["writes"])
                if res["done"]:
                    break
        except RuntimeError:
            self.m_jobs.inc(queue="fanout", result="crash")
            return "crash"
        self.m_fanout_lag.observe((self.clock.now_ms() - self.ready_ms.get(post.post_id, post.created_ms)) / 1000)
        self.fanout_q.ack(job)
        self.m_jobs.inc(queue="fanout", result="ok")
        return "ok"

    def process_pending(self, max_jobs: int = 100_000, rid: str | None = None) -> dict:
        """Run the media and fan-out workers until no job is visible now; returns outcomes."""
        out: dict[str, int] = {}
        with self._lock:
            for _ in range(max_jobs):
                job = self.media_q.receive()
                if job is not None:
                    r = "media_" + self._handle_media(job, rid)
                else:
                    job = self.fanout_q.receive()
                    if job is None:
                        break
                    r = "fanout_" + self._handle_fanout(job)
                out[r] = out.get(r, 0) + 1
        return out

    def get_post(self, viewer: int, post_id: int) -> dict:
        """A post as ``viewer`` may see it (404 when not allowed, so existence does not leak)."""
        with self._lock:
            self._user(viewer)
            p = self._post(post_id)
            if not self._can_see_post(viewer, p):
                raise ApiError(404, "unknown_post")
            return self.post_view(viewer, p)

    def delete_post(self, user_id: int, post_id: int, rid: str | None = None) -> dict:
        """Delete: hidden at once everywhere (read-time checks); media purged when no post uses it."""
        with self._lock:
            p = self._post(post_id)
            if p.author_id != user_id:
                raise ApiError(403, "not_author")
            p.deleted = True
            self.posts.remove_from_timeline(p)
            purged = 0
            row = self.posts.media.get(p.media_hash) if p.media_hash else None
            if row is not None:
                row.refs.discard(post_id)
                if not row.refs:  # last post using these bytes: delete and invalidate the edges
                    for name in VARIANTS:
                        self.store.delete(f"media/{row.content_hash}/{name}")
                        purged += self.cdn.purge(Cdn.path_for(row.content_hash, name))
                    self.store.delete(f"originals/{row.content_hash}")
                    del self.posts.media[row.content_hash]
                    self.stats["purged_paths"] += len(VARIANTS)
            self.m_posts.inc(result="deleted")
            log_event(LOGGER, "post_deleted", rid, post_id=post_id, edge_entries_purged=purged)
            return {"deleted": True, "edge_entries_purged": purged, "media_shared": bool(row and row.refs)}

    # -- likes and comments ------------------------------------------------------------
    def like(self, user_id: int, post_id: int, liked: bool = True, seq: int | None = None,
             rid: str | None = None) -> dict:
        """Apply a like or unlike intent with a version; the counter moves only on a real change."""
        with self._lock:
            self._user(user_id)
            p = self._post(post_id)
            if not self._can_see_post(user_id, p) or p.status != "ready":
                raise ApiError(404, "unknown_post")
            version = int(seq) if seq is not None else next(self._like_seq)
            result = self.likes.apply(post_id, user_id, liked, version)
            if result == "changed":
                lost = self.faults["lose_counter_writes"]
                if lost["remaining"] > 0:
                    lost["remaining"] -= 1  # the row was written, the counter write was lost (drift)
                else:
                    self.counters.incr(post_id, user_id, 1 if liked else -1)
                if liked:
                    self.feed.note_interaction(user_id, p.author_id)
            self.m_likes.inc(result=result)
            return {"liked": self.likes.liked(post_id, user_id), "result": result, "version": version,
                    "like_count": self.counters.cached(post_id, user_id)}

    def comment(self, user_id: int, post_id: int, text: str, rid: str | None = None) -> dict:
        """Add a comment (stored on the post's shard)."""
        with self._lock:
            self._user(user_id)
            p = self._post(post_id)
            if not self._can_see_post(user_id, p) or p.status != "ready":
                raise ApiError(404, "unknown_post")
            if not isinstance(text, str) or not 1 <= len(text) <= MAX_COMMENT:
                raise ApiError(400, "bad_text")
            c = Comment(self.ids.next_id(id_shard(post_id)), post_id, user_id, text, self.clock.now_ms())
            self.posts.add_comment(c)
            self.feed.note_interaction(user_id, p.author_id)
            self.m_comments.inc()
            return {"comment_id": str(c.comment_id), "post_id": str(post_id), "user_id": str(user_id), "text": text}

    def comments(self, viewer: int, post_id: int) -> list[dict]:
        """Comments the viewer may see (commenters blocked either way are hidden)."""
        with self._lock:
            p = self._post(post_id)
            if not self._can_see_post(viewer, p):
                raise ApiError(404, "unknown_post")
            return [{"comment_id": str(c.comment_id), "user_id": str(c.user_id), "text": c.text}
                    for c in self.posts.comments(post_id) if not self.graph.blocked_either(viewer, c.user_id)]

    # -- feed -------------------------------------------------------------------------------
    def read_feed(self, viewer: int, limit: int = 10, cursor: str | None = None,
                  rid: str | None = None) -> tuple[dict, ReadStats]:
        """One feed page for ``viewer`` and the work it took."""
        with self._lock:
            self._user(viewer)
            try:
                page, stats = self.feed.read(viewer, limit, cursor)
            except CursorExpired:
                raise ApiError(410, "cursor_expired", "start again without a cursor") from None
            except ValueError:
                raise ApiError(400, "bad_cursor") from None
            path = "page" if cursor else ("cold_rebuild" if stats.cold_rebuild else
                                          "cache_hit" if stats.cache_hit else "pull")
            self.m_feed_reads.inc(path=path)
            self.m_feed_served.inc(len(page["posts"]))
            self.m_feed_filtered.inc(stats.filtered)
            self.m_timelines.inc(stats.timelines_pulled)
            out = {"posts": [self.post_view(viewer, p, full=False) for p in page["posts"]],
                   "next_cursor": page["next_cursor"], "watermark": str(page["watermark"])}
            return out, stats

    def new_posts(self, viewer: int, watermark: int) -> dict:
        """How many visible posts arrived above the watermark of the first page."""
        with self._lock:
            self._user(viewer)
            return {"new_posts": self.feed.new_posts_count(viewer, watermark)}

    # -- stories ------------------------------------------------------------------------------
    def add_story(self, user_id: int, upload_id: str, rid: str | None = None) -> dict:
        """A story from an uploaded photo (processed inline here; the same pipeline in production)."""
        with self._lock:
            self._user(user_id)
            up = self.uploads.get(upload_id)
            if up is None or up["user"] != user_id:
                raise ApiError(404, "unknown_upload")
            try:
                row, _ = self._materialize(upload_id)
            except CorruptImage as e:
                raise ApiError(422, "corrupt_image", str(e)) from None
            row.refs.add(-1)  # stories pin their media (simplified: never purged while stories exist)
            s = self.stories.add(self.ids.next_id(id_shard(user_id)), user_id, row.content_hash,
                                 self.clock.now_ms())
            return {"story_id": str(s.story_id), "expires_ms": s.expires_ms}

    def stories_for(self, viewer: int) -> list[dict]:
        """Active stories of the viewer and of followees the viewer may see."""
        with self._lock:
            self._user(viewer)
            now = self.clock.now_ms()
            out = []
            for author in [viewer, *self.graph.following_of(viewer)]:
                if not self.graph.can_view(viewer, author):
                    continue
                for s in self.stories.active(author, now):
                    out.append({"story_id": str(s.story_id), "author_id": str(author),
                                "expires_ms": s.expires_ms,
                                "url": self.cdn.signed_url(Cdn.path_for(s.media_hash, "feed"), now)})
            return out

    def sweep_stories(self) -> int:
        """Run the TTL sweeper once."""
        with self._lock:
            return self.stories.sweep(self.clock.now_ms())

    # -- media delivery ----------------------------------------------------------------------
    def media_get(self, path: str, expires: int, sig: str, client: str = "anon") -> tuple[int, bytes, str]:
        """Serve a variant through the client's edge."""
        status, data, cache = self.cdn.get(self.cdn.edge_for(client), path, expires, sig, self.clock.now_ms())
        self.m_cdn.inc(result=cache if status != 404 else "NOT_FOUND")
        return status, data, cache

    # -- background work ------------------------------------------------------------------------
    def aggregate_counters(self) -> dict:
        """Fold sharded counter rows into the cached totals."""
        with self._lock:
            return self.counters.aggregate()

    def reconcile_counters(self) -> dict:
        """Recount likes from the rows and repair counter drift."""
        with self._lock:
            fixed = 0
            for p in self.posts.all_posts():
                diff = self.counters.reconcile(p.post_id, self.likes.count(p.post_id))
                fixed += diff != 0
            self.stats["counter_drift_fixed"] += fixed
            self.counters.aggregate()
            return {"posts_fixed": fixed}

    def tick(self) -> dict:
        """One round of background work (what the ``make run`` worker thread calls)."""
        with self._lock:
            out = {"jobs": self.process_pending(), "relayed": self.relay_follows()}
            if self.counters.due():
                out["aggregated"] = self.counters.aggregate()
            out["stories_swept"] = self.stories.sweep(self.clock.now_ms())
            return out

    # -- partitioning -----------------------------------------------------------------------------
    def rows_per_logical(self) -> dict[int, int]:
        """Rows per logical shard over users, graph, posts, comments and feed caches."""
        with self._lock:
            out: dict[int, int] = {}
            for part in (self.graph.rows_per_logical(), self.posts.rows_per_logical(), self.cache.per_logical()):
                for k, v in part.items():
                    out[k] = out.get(k, 0) + v
            return out

    def rebalance(self, add_node: str | None = None, tolerance: float = 0.05) -> dict:
        """Add a node (optional) and move logical shards by row count."""
        with self._lock:
            weights = {i: float(v) for i, v in self.rows_per_logical().items()}
            if add_node:
                return self.shard_map.add_node(add_node, weights, tolerance)
            return self.shard_map.rebalance(weights, tolerance)

    def lose_cache_node(self, node: str) -> int:
        """The feed-cache node holding ``node``'s logical shards died; returns viewers now cold."""
        with self._lock:
            return self.cache.lose_logical(set(self.shard_map.shards_on(node)))
