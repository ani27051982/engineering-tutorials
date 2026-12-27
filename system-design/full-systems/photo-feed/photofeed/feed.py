"""The home feed: hybrid fan-out, read-time privacy filter, ranking and stable pagination.

**Write path (fan-out on write).** When a post becomes ``ready``, its id is
pushed into the feed cache of every follower: one write per follower
(*write amplification* = followers). Reads are then one cache read. The
fan-out job reads the follower list in pages and records a checkpoint after
each page, so a crashed job resumes where it stopped; inserts are
idempotent (a set keyed by post id), so a replayed page does no harm.

**Read path (fan-out on read).** A celebrity with millions of followers
would turn one post into millions of writes (a *post storm*). Authors above
``threshold`` followers are not pushed: readers pull the celebrity's recent
posts from the author timeline index at read time and merge them with their
cached feed. A threshold with hysteresis (enter at ``threshold``, leave at
80% of it) stops an author near the line from flapping, and a reader keeps
pulling an author for ``pull_window_ms`` after their last pulled post, so a
post made while the author was a celebrity does not vanish when they drop
below the threshold.

**Privacy at read time.** The cache holds post ids only. Every page checks
each candidate against the current state: post not deleted, author not
blocked in either direction, viewer still follows the author (or is the
author), post ready (or the viewer's own). A block, an unfollow or a delete
takes effect on the next page even though the cache still holds the id.
``filter_on_read=False`` reproduces the leak.

**Read your own post.** The viewer's own recent posts are merged in at read
time, including ``processing`` ones, so a new post shows up for its author
immediately; followers see it once processing and fan-out are done
(eventual).

**Ranking.** score = 1000 x recency (half-life 6 h) + 300 x affinity (how
often the viewer liked or commented on the author, a like taken back not
counted, capped at 10) + 200 x
engagement (log of likes and comments), an integer, ties broken by newer
id. **Pagination** must not repeat or skip posts when new posts arrive or
scores change while the user scrolls: the first page ranks every candidate
once and stores the ranked id list in a feed session (about 4 KB, 15
minutes, at most ``sessions_max`` of them); the cursor is
``session:offset``. The page also returns a *watermark*, the largest id
that could exist at that moment. Posts that became ready after it are counted
for a "new posts" pill instead of shifting the list. An expired session
answers 410 and the client starts again from the top.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import base64
import bisect
import itertools
import math
import threading
from collections import OrderedDict
from dataclasses import dataclass, field

from photofeed.clock import Clock
from photofeed.counters import ShardedCounters
from photofeed.graph import SocialGraph
from photofeed.ids import id_shard, id_time_ms, min_id_at
from photofeed.posts import Post, PostStore


class FeedCache:
    """Per-viewer bounded list of post ids (and authors), partitioned by the viewer. Thread-safe.

    A viewer with no entry is *cold* (new cache node, eviction, node loss):
    the read path rebuilds it by pulling (fan-out on read) and only then is
    it *warm*. Fan-out writes only into warm feeds, because inserting one new
    post into a cold feed would create a feed that looks warm but holds only
    that post.
    """

    ENTRY_BYTES = 16  # post id + author id
    VIEWER_BYTES = 64  # key and list overhead

    def __init__(self, cap: int = 500) -> None:
        """Feeds hold at most ``cap`` ids (the oldest is dropped)."""
        self.cap = cap
        self._feeds: dict[int, list[tuple[int, int]]] = {}  # viewer -> ascending (post_id, author)
        self._lock = threading.Lock()
        self.inserts = 0
        self.duplicates = 0

    def warm(self, viewer: int, entries: list[tuple[int, int]] = ()) -> None:
        """Create (or replace) a viewer's feed."""
        with self._lock:
            self._feeds[viewer] = sorted(set(entries))[-self.cap:]

    def insert(self, viewer: int, post_id: int, author: int) -> str:
        """``"inserted"``, ``"duplicate"``, ``"cold"`` (no feed: skipped) or ``"too_old"``."""
        with self._lock:
            feed = self._feeds.get(viewer)
            if feed is None:
                return "cold"
            item = (post_id, author)
            i = bisect.bisect_left(feed, item)
            if i < len(feed) and feed[i] == item:
                self.duplicates += 1
                return "duplicate"
            if len(feed) >= self.cap and i == 0:
                return "too_old"
            feed.insert(i, item)
            if len(feed) > self.cap:
                feed.pop(0)
            self.inserts += 1
            return "inserted"

    def get(self, viewer: int) -> list[tuple[int, int]] | None:
        """Newest first, or None when cold."""
        with self._lock:
            feed = self._feeds.get(viewer)
            return None if feed is None else feed[::-1]

    def drop(self, viewer: int) -> None:
        """Evict one viewer."""
        with self._lock:
            self._feeds.pop(viewer, None)

    def lose_logical(self, logical: set[int]) -> int:
        """A cache node died: every viewer on these logical shards is cold now; returns how many."""
        with self._lock:
            doomed = [v for v in self._feeds if id_shard(v) in logical]
            for v in doomed:
                del self._feeds[v]
            return len(doomed)

    def entries(self) -> int:
        """Ids held over all viewers."""
        with self._lock:
            return sum(len(f) for f in self._feeds.values())

    def memory_bytes(self) -> int:
        """Estimated memory of the cache."""
        with self._lock:
            return sum(self.VIEWER_BYTES + self.ENTRY_BYTES * len(f) for f in self._feeds.values())

    def per_logical(self) -> dict[int, int]:
        """Entries per logical shard of the viewer."""
        out: dict[int, int] = {}
        with self._lock:
            for v, f in self._feeds.items():
                out[id_shard(v)] = out.get(id_shard(v), 0) + len(f)
        return out


@dataclass
class FeedConfig:
    """Knobs of the feed."""

    strategy: str = "hybrid"  # "push", "pull" or "hybrid"
    threshold: int = 1_000  # followers above which an author is pulled (hybrid)
    exit_ratio: float = 0.8  # leave celebrity mode below threshold x exit_ratio
    pull_window_ms: int = 7 * 86_400_000  # keep pulling an author this long after their last pulled post
    pull_per_author: int = 20  # newest posts taken from one author by a pull, a backfill or a cold rebuild
    max_pull_authors: int = 100  # at most this many celebrities per read, the latest to post first
    own_posts: int = 20
    page_size_max: int = 50
    session_cap: int = 500  # ranked ids kept per session
    session_ttl_ms: int = 15 * 60_000
    sessions_max: int = 10_000  # for all viewers together; the least recently used goes first (410)
    filter_on_read: bool = True
    half_life_ms: int = 6 * 3_600_000
    w_recency: int = 1_000
    w_affinity: int = 300
    w_engagement: int = 200
    followers_page: int = 1_000


@dataclass
class ReadStats:
    """Work done by one feed read (the simulation turns it into latency)."""

    cache_hit: bool = False
    cold_rebuild: bool = False
    timelines_pulled: int = 0
    candidates: int = 0
    privacy_checks: int = 0
    filtered: int = 0
    ranked: int = 0
    returned: int = 0
    pulled_authors: list[int] = field(default_factory=list)


class FeedSessions:
    """Ranked id lists per first-page request, LRU with a TTL. Thread-safe."""

    def __init__(self, ttl_ms: int, cap: int) -> None:
        """At most ``cap`` sessions, each for ``ttl_ms``."""
        self.ttl_ms = ttl_ms
        self.cap = cap
        self._s: OrderedDict[str, tuple[int, list[int], int, int]] = OrderedDict()
        self._ids = itertools.count(1)
        self._lock = threading.Lock()
        self.expired = 0

    def create(self, viewer: int, ids: list[int], watermark: int, now: int) -> str:
        """Store a ranked list; returns the session id."""
        self.sweep(now)
        with self._lock:
            sid = f"s{next(self._ids)}"
            self._s[sid] = (viewer, ids, watermark, now)
            while len(self._s) > self.cap:
                self._s.popitem(last=False)
            return sid

    def sweep(self, now: int) -> int:
        """Drop expired sessions from the least recently used end; returns how many.

        A session used after its neighbours can hide behind them for a while,
        never longer than one more ``ttl_ms``.
        """
        n = 0
        with self._lock:
            while self._s and now - next(iter(self._s.values()))[3] > self.ttl_ms:
                self._s.popitem(last=False)
                n += 1
        return n

    def get(self, sid: str, viewer: int, now: int) -> tuple[list[int], int] | None:
        """(ids, watermark), or None if unknown, expired or another viewer's."""
        with self._lock:
            got = self._s.get(sid)
            if got is None or got[0] != viewer or now - got[3] > self.ttl_ms:
                if got is not None:
                    self.expired += 1
                return None
            self._s.move_to_end(sid)
            return got[1], got[2]

    def __len__(self) -> int:
        with self._lock:
            return len(self._s)


def encode_cursor(sid: str, offset: int) -> str:
    """Opaque cursor (clients must not parse it)."""
    return base64.urlsafe_b64encode(f"{sid}:{offset}".encode()).decode().rstrip("=")


def decode_cursor(cursor: str) -> tuple[str, int]:
    """Inverse of :func:`encode_cursor`; ValueError if malformed."""
    try:
        raw = base64.urlsafe_b64decode(cursor + "=" * (-len(cursor) % 4)).decode()
        sid, off = raw.split(":")
        offset = int(off)
    except (ValueError, UnicodeDecodeError):
        raise ValueError("bad cursor") from None
    if offset < 0 or not sid.startswith("s"):
        raise ValueError("bad cursor")
    return sid, offset


class CursorExpired(Exception):
    """The feed session behind a cursor is gone (answered 410: start from the top)."""


class FeedService:
    """Fan-out, the read path, ranking and sessions. Thread-safe through the caller's lock."""

    def __init__(self, clock: Clock, graph: SocialGraph, posts: PostStore, counters: ShardedCounters,
                 cache: FeedCache, config: FeedConfig) -> None:
        """Wire the feed to the graph, posts, counters and cache."""
        self.clock = clock
        self.graph = graph
        self.posts = posts
        self.counters = counters
        self.cache = cache
        self.cfg = config
        self.sessions = FeedSessions(config.session_ttl_ms, config.sessions_max)
        self.interactions: dict[tuple[int, int], int] = {}
        self._celebs: set[int] = set()
        self._last_pull_post: dict[int, int] = {}
        self.progress: dict[int, int] = {}  # post -> last follower done (fan-out checkpoint)
        self.stats = {"fanout_writes": 0, "fanout_inserted": 0, "fanout_skipped_cold": 0, "posts_pushed": 0,
                      "posts_pulled": 0, "cold_rebuilds": 0, "leaks_prevented": 0}

    # -- delivery mode -----------------------------------------------------------
    def mode_for(self, author: int) -> str:
        """``"push"`` or ``"pull"`` for the author's next post (hysteresis around the threshold)."""
        if self.cfg.strategy == "push":
            return "push"
        if self.cfg.strategy == "pull":
            return "pull"
        n = self.graph.follower_count(author)
        if author in self._celebs:
            if n < self.cfg.threshold * self.cfg.exit_ratio:
                self._celebs.discard(author)
        elif n > self.cfg.threshold:
            self._celebs.add(author)
        return "pull" if author in self._celebs else "push"

    def is_celebrity(self, author: int) -> bool:
        """True while the author's posts are delivered by pull."""
        return author in self._celebs

    # -- write path ---------------------------------------------------------------
    def start_delivery(self, post: Post) -> str:
        """Decide push or pull for a ready post; a pull post needs no fan-out job."""
        mode = self.mode_for(post.author_id)
        post.delivery = mode
        if mode == "pull":
            self._last_pull_post[post.author_id] = max(self._last_pull_post.get(post.author_id, 0), post.post_id)
            self.stats["posts_pulled"] += 1
        else:
            self.stats["posts_pushed"] += 1
        return mode

    def fanout_page(self, post: Post, crash_after: int | None = None) -> dict:
        """Push the post into one page of followers' feeds, then checkpoint.

        Returns ``{"done", "writes", "inserted"}``; a follower whose feed is
        cold is skipped and is not a write. ``crash_after`` simulates
        a worker dying after that many writes of this page (before the
        checkpoint): the retried job replays the page, and the inserts it
        repeats are duplicates, not double posts.
        """
        after = self.progress.get(post.post_id, -1)
        page = self.graph.followers_page(post.author_id, after, self.cfg.followers_page)
        writes = inserted = 0
        for i, follower in enumerate(page):
            if crash_after is not None and i >= crash_after:
                raise RuntimeError(f"fan-out worker crashed after {i} writes")
            got = self.cache.insert(follower, post.post_id, post.author_id)
            writes += got != "cold"
            inserted += got == "inserted"
            self.stats["fanout_skipped_cold"] += got == "cold"
        self.stats["fanout_writes"] += writes
        self.stats["fanout_inserted"] += inserted
        if page:
            self.progress[post.post_id] = page[-1]
        done = len(page) < self.cfg.followers_page
        if done:
            self.progress.pop(post.post_id, None)
        return {"done": done, "writes": writes, "inserted": inserted}

    def backfill(self, follower: int, followee: int) -> int:
        """A new follow: push the followee's recent posts into the follower's warm feed.

        What counts is how each post was delivered, not the followee's mode
        now: a pull post is read from the timeline by every follower, a
        pushed one is only in the feeds it was written to.
        """
        self.mode_for(followee)  # the follower count changed: the hysteresis may switch
        n = 0
        for pid in self.posts.recent(followee, self.cfg.pull_per_author):
            p = self.posts.get(pid)
            if p and p.status == "ready" and p.delivery == "push" and not p.deleted:
                n += self.cache.insert(follower, pid, followee) == "inserted"
        return n

    def note_interaction(self, viewer: int, author: int, delta: int = 1) -> None:
        """A like or a comment from ``viewer`` on ``author``'s post (affinity); -1 takes a like back."""
        if viewer != author:
            self.interactions[(viewer, author)] = max(0, self.interactions.get((viewer, author), 0) + delta)

    # -- read path ------------------------------------------------------------------
    def visible(self, viewer: int, post: Post | None) -> bool:
        """May this post appear in ``viewer``'s feed right now?"""
        if post is None:
            return False
        if not self.cfg.filter_on_read:
            return True  # the leak: trust whatever the cache holds
        if post.deleted:
            return False
        if post.author_id == viewer:
            return post.status != "failed"
        return (post.status == "ready" and self.graph.follows(viewer, post.author_id)
                and not self.graph.blocked_either(viewer, post.author_id))

    def _pull_authors(self, viewer: int, followees: list[int]) -> list[int]:
        if self.cfg.strategy == "pull":
            return followees
        if self.cfg.strategy == "push":
            return []
        since = min_id_at(self.clock.now_ms() - self.cfg.pull_window_ms)
        recent = [(self._last_pull_post[a], a) for a in followees if self._last_pull_post.get(a, 0) >= since]
        recent.sort(reverse=True)
        return [a for _, a in recent[:self.cfg.max_pull_authors]]

    def candidates(self, viewer: int, stats: ReadStats) -> list[tuple[int, int]]:
        """Every post id that may go into the viewer's feed (before filtering), newest first."""
        found: dict[int, int] = {pid: viewer for pid in self.posts.recent(viewer, self.cfg.own_posts)}
        followees = self.graph.following_of(viewer)
        if self.cfg.strategy != "pull":
            cached = self.cache.get(viewer)
            if cached is None:  # cold: rebuild by pulling every followee, then warm the cache
                stats.cold_rebuild = True
                self.stats["cold_rebuilds"] += 1
                rebuilt = []
                for a in followees:
                    stats.timelines_pulled += 1
                    for pid in self.posts.recent(a, self.cfg.pull_per_author):
                        p = self.posts.get(pid)
                        if p and p.status == "ready" and p.delivery == "push":
                            rebuilt.append((pid, a))
                self.cache.warm(viewer, rebuilt)
                cached = self.cache.get(viewer) or []
            else:
                stats.cache_hit = True
            for pid, a in cached:
                found.setdefault(pid, a)
        for a in self._pull_authors(viewer, followees):
            stats.timelines_pulled += 1
            stats.pulled_authors.append(a)
            for pid in self.posts.recent(a, self.cfg.pull_per_author):
                found.setdefault(pid, a)
        stats.candidates = len(found)
        return sorted(found.items(), reverse=True)

    def score(self, viewer: int, post: Post, now: int) -> int:
        """Integer ranking score (deterministic)."""
        age = max(0, now - id_time_ms(post.post_id))
        recency = 0.5 ** (age / self.cfg.half_life_ms)
        affinity = min(1.0, self.interactions.get((viewer, post.author_id), 0) / 10)
        likes = self.counters.cached(post.post_id)
        engagement = min(1.0, math.log1p(likes + 2 * post.comment_count) / math.log1p(100_000))
        return round(self.cfg.w_recency * recency + self.cfg.w_affinity * affinity
                     + self.cfg.w_engagement * engagement)

    def rank(self, viewer: int, posts: list[Post], now: int) -> list[Post]:
        """Highest score first, ties by newer id."""
        return sorted(posts, key=lambda p: (-self.score(viewer, p, now), -p.post_id))

    def read(self, viewer: int, limit: int = 10, cursor: str | None = None) -> tuple[dict, ReadStats]:
        """One page: ``{"posts": [Post], "next_cursor", "watermark", "session"}`` and the work done."""
        stats = ReadStats()
        now = self.clock.now_ms()
        limit = max(1, min(limit, self.cfg.page_size_max))
        if cursor:
            sid, offset = decode_cursor(cursor)
            got = self.sessions.get(sid, viewer, now)
            if got is None:
                raise CursorExpired(sid)
            ids, watermark = got
        else:
            cands = self.candidates(viewer, stats)
            # The time of this page, written as an id. Not the newest post's id: a post can be created before
            # this page and become ready after it, and the pill must count it.
            watermark = min_id_at(now + 1) - 1
            visible = []
            for pid, _ in cands:
                p = self.posts.get(pid)
                stats.privacy_checks += 1
                if self.visible(viewer, p):
                    visible.append(p)
                else:
                    stats.filtered += 1
            stats.ranked = len(visible)
            ids = [p.post_id for p in self.rank(viewer, visible, now)][:self.cfg.session_cap]
            offset = 0
            # a feed that fits on one page needs no session
            sid = self.sessions.create(viewer, ids, watermark, now) if len(ids) > limit else ""
        out = []
        for pid in ids[offset:offset + limit]:
            p = self.posts.get(pid)
            stats.privacy_checks += bool(cursor)
            if self.visible(viewer, p):  # checked again: a block or delete since the first page applies now
                out.append(p)
            elif cursor:
                stats.filtered += 1
                self.stats["leaks_prevented"] += 1
        stats.returned = len(out)
        nxt = encode_cursor(sid, offset + limit) if offset + limit < len(ids) else None
        return {"posts": out, "next_cursor": nxt, "watermark": watermark, "session": sid}, stats

    def new_posts_count(self, viewer: int, watermark: int) -> int:
        """Visible posts the page behind ``watermark`` could not show (the "new posts" pill).

        Created after it, or created before and ready after it. The viewer's
        own post is on the page while it is processing, so there only the
        creation counts.
        """
        stats = ReadStats()
        since = id_time_ms(watermark)
        n = 0
        for pid, _ in self.candidates(viewer, stats):
            p = self.posts.get(pid)
            if self.visible(viewer, p) and (pid > watermark or (p.author_id != viewer and p.ready_ms > since)):
                n += 1
        return n

    def naive_offset_page(self, viewer: int, offset: int, limit: int) -> list[int]:
        """The bug: rank live candidates on every page and slice by offset (repeats and skips)."""
        stats = ReadStats()
        visible = [self.posts.get(pid) for pid, _ in self.candidates(viewer, stats)]
        visible = [p for p in visible if self.visible(viewer, p)]
        return [p.post_id for p in self.rank(viewer, visible, self.clock.now_ms())][offset:offset + limit]
