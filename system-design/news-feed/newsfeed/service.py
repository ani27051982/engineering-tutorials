"""The feed service: the examples working together, independent of HTTP.

Publishing a post stores it and hands it to the fan-out strategy (by default
the hybrid of example 3, built from examples 1 and 2; with
``fanout_factory=scaled_fanout(...)`` the production shape in
:mod:`newsfeed.scaled`, with a sharded timeline cache and an asynchronous,
partitioned fan-out queue). Reading a feed asks the strategy for the newest
``candidate_limit`` posts made at or before the snapshot time, runs them
through the ranking pipeline (:mod:`newsfeed.pipeline`: seen filter, feature
fetch with a deadline, recency fallback) and cuts one page with a cursor
(example 5).

Ranking only the newest few hundred candidates is the usual two-stage shape:
a cheap *candidate generation* step bounds the work, then the more expensive
*ranking* step orders that small set. It is also where a feed ends: a scroll
stops after ``candidate_limit`` posts.

There is no login here: a user is whatever name the caller gives. A real
service takes the user from the session, never from the request.

Every operation updates the metrics registry that ``GET /metrics`` prints.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import threading
from collections.abc import Callable

from newsfeed.clock import Clock, SequentialIds, SystemClock
from newsfeed.hybrid import HybridFeed
from newsfeed.metrics import Registry
from newsfeed.model import FollowGraph, Post, PostStore, check_user
from newsfeed.pagination import Cursor, Page, cursor_page
from newsfeed.pipeline import RankingPipeline
from newsfeed.ranking import AffinityStore, FeedRanker
from newsfeed.scaled import ScaledFeed
from newsfeed.strategy import FeedStrategy

#: Largest page a client may ask for.
MAX_PAGE = 100

FanoutFactory = Callable[[PostStore, FollowGraph, Clock], FeedStrategy]


def scaled_fanout(**options) -> FanoutFactory:
    """A factory for :class:`ScaledFeed` with ``options`` (celebrity_threshold, shards, ttl_ms, ...)."""
    return lambda store, graph, clock: ScaledFeed(store, graph, clock, **options)


class NewsFeedService:
    """Posts, follows, likes and ranked, paginated feeds. Thread-safe."""

    def __init__(
        self,
        clock: Clock | None = None,
        celebrity_threshold: int = 1_000,
        cache_size: int = 500,
        candidate_limit: int = 200,
        ranker: FeedRanker | None = None,
        *,
        fanout_factory: FanoutFactory | None = None,
        pipeline: RankingPipeline | None = None,
        auto_drain: bool = True,
        registry: Registry | None = None,
    ) -> None:
        """Wire the store, graph, fan-out, ranking pipeline and metrics together.

        ``auto_drain`` (asynchronous fan-out only) runs the fan-out workers
        inline after every write, which keeps tests deterministic; the demo
        server turns it off and runs the workers on a background thread
        (:meth:`start_workers`), so followers see posts a moment later.
        """
        self.clock = clock or SystemClock()
        self.store = PostStore(self.clock, SequentialIds())
        self.graph = FollowGraph()
        if fanout_factory is None:
            self.fanout: FeedStrategy = HybridFeed(self.store, self.graph, celebrity_threshold, cache_size)
        else:
            self.fanout = fanout_factory(self.store, self.graph, self.clock)
        self.ranker = ranker or (pipeline.ranker if pipeline else FeedRanker(AffinityStore()))
        self.pipeline = pipeline or RankingPipeline(self.ranker)
        self.candidate_limit = candidate_limit
        self.auto_drain = auto_drain
        # One lock for the whole service: http.server runs each request on its own
        # thread, and a fan-out must not interleave with a read of the same cache.
        self._lock = threading.RLock()
        self._workers_stop: threading.Event | None = None
        self.registry = registry or Registry()
        self._init_metrics()

    # -- metrics ----------------------------------------------------------------------------
    def _scaled_value(self, read: Callable[[ScaledFeed], float]) -> Callable[[], float]:
        def value() -> float:
            with self._lock:
                return float(read(self.fanout)) if isinstance(self.fanout, ScaledFeed) else 0.0
        return value

    def _init_metrics(self) -> None:
        r = self.registry
        self.m_requests = r.counter("http_requests_total", "HTTP requests by method, route and status",
                                    ("method", "route", "status"))
        self.m_latency = r.histogram("http_request_duration_seconds", "HTTP request latency in seconds")
        self.m_posts = r.counter("posts_published_total", "Posts accepted")
        self.m_deletes = r.counter("posts_deleted_total", "Posts deleted")
        self.m_follows = r.counter("follow_changes_total", "Follow graph changes", ("change",))
        self.m_feeds = r.counter("feed_reads_total", "Feed pages served, by ranking used", ("ranking",))
        self.m_fallbacks = r.counter("ranking_fallbacks_total",
                                     "Pages ranked by recency alone, by reason", ("reason",))
        self.m_seen = r.counter("feed_seen_filtered_total", "Already-seen posts dropped from fresh pages")
        self.m_items = r.histogram("feed_page_items", "Items per served page",
                                   buckets=(0, 1, 5, 10, 20, 50, 100), window=1_000)
        r.counter("fanout_cache_writes_total", "Post IDs written into timelines by fan-out",
                  fn=lambda: self.fanout.counters.feed_writes)
        r.counter("fanout_timeline_reads_total", "Author timelines read at feed time (pull path)",
                  fn=lambda: self.fanout.counters.timeline_reads)
        r.gauge("fanout_queue_depth", "Fan-out tasks waiting or in flight",
                fn=self._scaled_value(lambda f: f.queue.depth()))
        r.gauge("fanout_queue_lag_ms", "Age of the oldest waiting fan-out task in ms",
                fn=self._scaled_value(self._queue_lag))
        r.counter("fanout_tasks_total", "Fan-out tasks enqueued",
                  fn=self._scaled_value(lambda f: f.queue.stats.enqueued))
        r.counter("fanout_tasks_rejected_total", "Fan-out tasks refused by a full partition (back-pressure)",
                  fn=self._scaled_value(lambda f: f.queue.stats.rejected))
        r.counter("fanout_spilled_posts_total", "Posts moved to the pull path because the queue was full",
                  fn=self._scaled_value(lambda f: f.spilled_posts))
        r.counter("fanout_worker_crashes_total", "Fan-out tasks that crashed or failed (and were redelivered)",
                  fn=self._scaled_value(lambda f: f.crashes))
        r.counter("timeline_cache_hits_total", "Timeline reads served from the cache",
                  fn=self._scaled_value(lambda f: f.cache.stats.hits))
        r.counter("timeline_cache_misses_total", "Timeline reads that had to rebuild from the post store",
                  fn=self._scaled_value(lambda f: f.cache.stats.misses))
        r.counter("timeline_cache_rebuilds_total", "Timelines rebuilt (miss or warm-up)",
                  fn=self._scaled_value(lambda f: f.cache.stats.rebuilds))
        r.gauge("timeline_cache_entries", "Post IDs held in timelines",
                fn=self._scaled_value(lambda f: f.cache.entries()))
        r.gauge("timeline_cache_bytes", "Estimated timeline memory in bytes",
                fn=self._scaled_value(lambda f: f.cache.memory_bytes()))
        r.gauge("pulled_authors", "Authors served from the pull path (celebrities and spilled)",
                fn=lambda: len(getattr(self.fanout, "pulled_authors", [])))

    def _queue_lag(self, fanout: ScaledFeed) -> int:
        oldest = fanout.queue.oldest_enqueued_at()
        return 0 if oldest is None else max(0, self.clock.now_ms() - oldest)

    # -- background fan-out -----------------------------------------------------------------
    def _after_write(self) -> None:
        if self.auto_drain and isinstance(self.fanout, ScaledFeed):
            self.fanout.drain()

    def drain(self) -> int:
        """Run the fan-out workers until the queue is empty; return tasks completed."""
        with self._lock:
            return self.fanout.drain() if isinstance(self.fanout, ScaledFeed) else 0

    def start_workers(self, interval_s: float = 0.01, batch: int = 200) -> None:
        """Run the fan-out workers on a daemon thread (the demo server's eventual consistency)."""
        if not isinstance(self.fanout, ScaledFeed) or self._workers_stop is not None:
            return
        stop = self._workers_stop = threading.Event()

        def loop() -> None:
            while not stop.wait(interval_s):
                with self._lock:
                    self.fanout.drain(max_tasks=batch)

        threading.Thread(target=loop, name="fanout-workers", daemon=True).start()

    def stop_workers(self) -> None:
        """Stop the background workers (tasks left in the queue stay there)."""
        if self._workers_stop is not None:
            self._workers_stop.set()
            self._workers_stop = None

    # -- writes ------------------------------------------------------------------------------
    def publish(self, author: str, text: str) -> Post:
        """Store a post and fan it out."""
        with self._lock:
            post = self.store.publish(author, text)
            self.fanout.on_publish(post)
            self.m_posts.inc()
            self._after_write()
            return post

    def delete_post(self, post_id: int, author: str) -> Post:
        """Delete a post for ``author``, who must have written it. Raises KeyError if there is no such post."""
        check_user(author)
        with self._lock:
            post = self.store.get(post_id)
            if post is None:
                raise KeyError(post_id)
            if author != post.author:
                raise PermissionError(f"post {post_id} belongs to {post.author}")
            followers = self.graph.followers(post.author)
            self.store.delete(post_id)
            self.fanout.on_delete(post, followers)
            self.m_deletes.inc()
            self._after_write()
            return post

    def follow(self, follower: str, followee: str) -> bool:
        """Follow; False if already following."""
        with self._lock:
            added = self.graph.follow(follower, followee)
            if added:
                self.fanout.on_follow(follower, followee)
                self.m_follows.inc(change="follow")
                self._after_write()
            return added

    def unfollow(self, follower: str, followee: str) -> bool:
        """Unfollow; False if not following."""
        with self._lock:
            removed = self.graph.unfollow(follower, followee)
            if removed:
                self.fanout.on_unfollow(follower, followee)
                self.m_follows.inc(change="unfollow")
                self._after_write()
            return removed

    def like(self, user: str, post_id: int) -> int:
        """Record a like; it raises ``user``'s affinity for the post's author. Returns the new count."""
        check_user(user)
        if type(post_id) is not int:  # not isinstance: True is an int, and 2.9 must not become post 2
            raise ValueError("post_id must be a whole number")
        with self._lock:
            post = self.store.get(post_id)
            if post is None:
                raise KeyError(post_id)
            return self.ranker.affinity.record(user, post.author)

    def session_start(self, user: str) -> bool:
        """The app opened: warm ``user``'s timeline now if it is not cached. True if it was rebuilt."""
        check_user(user)
        with self._lock:
            warm = getattr(self.fanout, "warm", None)
            return bool(warm(user)) if warm else False

    # -- reads -------------------------------------------------------------------------------
    def feed(self, user: str, limit: int = 20, cursor: str | None = None, hide_seen: bool = False) -> Page:
        """One page of ``user``'s ranked feed; pass ``next_cursor`` back for the next page.

        ``hide_seen`` drops posts this user was already shown (before this
        scroll started); every served item is recorded as seen.
        """
        if not 1 <= limit <= MAX_PAGE:
            raise ValueError(f"limit must be between 1 and {MAX_PAGE}")
        check_user(user)
        after = Cursor.decode(cursor) if cursor else None
        with self._lock:
            as_of = after.as_of if after else self.clock.now_ms()
            candidates = self.fanout.read(user, self.candidate_limit, as_of)
            result = self.pipeline.rank(user, candidates, as_of, hide_seen,
                                        recency_only=bool(after and after.recency_only))
            page = cursor_page(result.ranked, limit, after, as_of, result.recency_only)
            self.pipeline.seen.mark(user, [i.post.post_id for i in page.items], self.clock.now_ms())
            self.m_feeds.inc(ranking=page.ranking)
            if result.recency_only and result.reason != "cursor":
                self.m_fallbacks.inc(reason=result.reason)
            if result.seen_filtered:
                self.m_seen.inc(result.seen_filtered)
            self.m_items.observe(len(page.items))
            return page

    def stats(self) -> dict:
        """Counts for ``GET /stats``."""
        with self._lock:
            out = {
                "posts": len(self.store),
                "users": len(self.graph.users()),
                "fanout": self.fanout.name,
                "celebrity_threshold": self.fanout.celebrity_threshold,
                "pulled_authors": self.fanout.pulled_authors,
                "work": self.fanout.counters.as_dict(),
            }
            if isinstance(self.fanout, ScaledFeed):
                out["queue_depth"] = self.fanout.queue.depth()
                out["timeline_cache"] = self.fanout.cache.stats.as_dict()
                out["spilled_posts"] = self.fanout.spilled_posts
            return out
