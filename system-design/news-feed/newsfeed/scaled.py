"""The hybrid feed as it runs at scale: sharded timelines, an async fan-out queue, eventual consistency.

:class:`ScaledFeed` keeps the read/write split of example 3 (push regular
authors, pull celebrities) but builds it from the production pieces:

* timelines in a :class:`~newsfeed.timeline_cache.ShardedTimelineCache`
  (sharded by user ID, trimmed to ``max_len``, optionally only for users who
  read recently, rebuilt from the post store on a miss);
* fan-out through a :class:`~newsfeed.fanout_queue.PartitionedQueue` drained
  by :class:`~newsfeed.fanout_queue.FanoutWorker` s, so publishing is cheap
  and followers see a post when a worker gets to it.

Consistency, named per operation (tests in ``tests/unit/test_scaled.py``):

=====================  ==========================  ======================================
Operation              Who sees it, when            How
=====================  ==========================  ======================================
publish                author: at once              own timeline written synchronously
                       (read-your-writes);          (and the author is always merged in)
                       followers: eventually
follow                 eventually                   backfill task on the followee's partition
unfollow               at once, for the follower    one timeline cleaned synchronously; a
                                                    queued push re-checks the edge
delete                 at once, for everyone        reads hydrate IDs through the store; the
                                                    removal fan-out cleans caches later
=====================  ==========================  ======================================

The window between "accepted" and "visible to followers" is the *freshness
lag*; the load test measures it per strategy.

Back-pressure: when an author's queue partition is full, the post is not
dropped and the publish is not slowed down. The author is moved to the pull
path (like a celebrity), so followers read the post straight from the store.
That costs read work until a backfill job pushes the author again, which is
why ``spilled_posts`` is a metric to alert on.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Callable

from newsfeed.clock import Clock, SystemClock
from newsfeed.fanout_queue import FanoutTask, FanoutWorker, PartitionedQueue, WorkerCrash
from newsfeed.model import FollowGraph, Post, PostStore
from newsfeed.strategy import FeedStrategy, merge_newest
from newsfeed.timeline_cache import HotTimelineCache, ShardedTimelineCache


class ScaledFeed(FeedStrategy):
    """Hybrid fan-out over a sharded timeline cache and a partitioned task queue."""

    name = "scaled"

    def __init__(
        self,
        store: PostStore,
        graph: FollowGraph,
        clock: Clock | None = None,
        *,
        celebrity_threshold: int = 1_000,
        shards: int = 4,
        max_len: int = 800,
        ttl_ms: int | None = None,
        partitions: int = 8,
        queue_capacity: int = 10_000,
        batch_size: int = 500,
        workers: int = 2,
        check_edge_on_write: bool = True,
        filter_on_read: bool = True,
        hot_cache_ttl_ms: int | None = None,
        hot_cache_depth: int = 200,
    ) -> None:
        """See the module docstring; every knob is something the load test varies.

        ``ttl_ms`` None caches a timeline for every user (kept complete at
        follow and publish time); a number caches only users who read within
        that window (Mastodon and Twitter do this for inactive users).
        """
        if celebrity_threshold < 1 or batch_size < 1 or workers < 1:
            raise ValueError("celebrity_threshold, batch_size and workers must be at least 1")
        super().__init__(store, graph)
        self.clock = clock or store.clock or SystemClock()
        self.celebrity_threshold = celebrity_threshold
        self.batch_size = batch_size
        self.cache_everyone = ttl_ms is None
        self.check_edge_on_write = check_edge_on_write
        self.filter_on_read = filter_on_read
        self.cache = ShardedTimelineCache(shards, max_len, ttl_ms, self.clock)
        self.queue = PartitionedQueue(partitions, queue_capacity)
        self.workers = [
            FanoutWorker(f"worker-{i}", self.queue, [p for p in range(partitions) if p % workers == i], self.apply)
            for i in range(min(workers, partitions))
        ]
        self.hot = HotTimelineCache(hot_cache_ttl_ms, hot_cache_depth, self.clock) if hot_cache_ttl_ms else None
        self._pulled: dict[str, None] = {}
        #: Called as ``on_write(task, user)`` for every timeline entry a push task writes
        #: (the load test records the freshness lag with it).
        self.on_write: Callable[[FanoutTask, str], None] | None = None
        self.spilled_posts = 0
        self.edge_skips = 0  # queued pushes skipped because the follower unfollowed meanwhile
        self.deleted_skips = 0  # queued pushes skipped because the post was deleted meanwhile
        self.filtered_on_read = 0  # cached entries hidden at read time (unfollowed author)
        self.rebuild_reads = 0  # timelines read from the store to rebuild cache misses
        self.pulled_reads = 0  # author timelines served on the pull path (store or hot cache)
        self.hot_stale_reads = 0  # pulled reads that missed a post because the hot cache was stale
        self.crashes = 0

    # -- policy -----------------------------------------------------------------------------
    def is_celebrity(self, author: str) -> bool:
        """True if ``author`` has at least ``celebrity_threshold`` followers now."""
        return self.graph.follower_count(author) >= self.celebrity_threshold

    @property
    def pulled_authors(self) -> list[str]:
        """Authors read at read time: celebrities and authors spilled by back-pressure."""
        return list(self._pulled)

    # -- timelines --------------------------------------------------------------------------
    def rebuild(self, user: str) -> None:
        """Fill ``user``'s timeline from the post store (cache miss, warm-up, new user).

        Only *pushed* authors are copied; pulled authors are merged at read
        time anyway, and copying them would bring celebrity posts back into
        millions of timelines.
        """
        authors = [a for a in [user, *self.graph.following(user)] if a not in self._pulled]
        lists = [self.store.recent(a, self.cache.max_len) for a in authors]
        self.rebuild_reads += len(lists)
        self.cache.put(user, [p.key() for p in merge_newest(lists, self.cache.max_len)])

    def warm(self, user: str) -> bool:
        """Cache warm-up when a returning user opens the app: rebuild now, before the first feed read.

        Returns True if a rebuild was needed. Called from ``POST /sessions/<user>``.
        """
        if self.cache.has(user):
            return False
        self.rebuild(user)
        return True

    def _ensure(self, user: str) -> None:
        if self.cache_everyone and not self.cache.has(user):
            self.rebuild(user)

    def _sync_counters(self) -> None:
        self.counters.feed_writes = self.cache.stats.writes

    # -- events -----------------------------------------------------------------------------
    def on_publish(self, post: Post) -> None:
        """Write the author's own timeline now; enqueue the followers' writes (or pull, if celebrity)."""
        self._ensure(post.author)
        self.cache.insert(post.author, post.key())  # read-your-writes for the author
        if self.is_celebrity(post.author):
            self._pulled[post.author] = None
        elif post.author not in self._pulled:
            followers = self.graph.followers(post.author)
            now = self.clock.now_ms()
            for i in range(0, len(followers), self.batch_size):
                batch = tuple(followers[i : i + self.batch_size])
                task = self.queue.new_task("push", post.author, post.post_id, post.created_at, batch, now)
                if not self.queue.offer(task):
                    # Back-pressure: degrade to pull for this author instead of dropping the post.
                    self._pulled[post.author] = None
                    self.spilled_posts += 1
                    break
        self._sync_counters()

    def on_follow(self, follower: str, followee: str) -> None:
        """Enqueue a backfill of the followee's recent posts (ordered with the followee's pushes)."""
        self._ensure(follower)
        if followee in self._pulled:
            return  # read live from the store
        task = self.queue.new_task("backfill", followee, 0, 0, (follower,), self.clock.now_ms())
        if not self.queue.offer(task):
            self.apply(task)  # one timeline, bounded work: do it inline rather than lose it

    def on_unfollow(self, follower: str, followee: str) -> None:
        """Clean the follower's one timeline synchronously (cheap, and the follower expects it at once)."""
        def keep(key: tuple[int, int]) -> bool:
            post = self.store.get(key[1])
            return post is not None and post.author != followee

        self.cache.remove(follower, keep)

    def on_delete(self, post: Post, followers: list[str]) -> None:
        """Enqueue removal from followers' timelines. Reads already skip the post (hydration)."""
        self.cache.remove_post(post.author, post.key())
        now = self.clock.now_ms()
        for i in range(0, len(followers), self.batch_size):
            batch = tuple(followers[i : i + self.batch_size])
            # If the partition is full the entries simply stay until trimmed: reads never show them.
            self.queue.offer(self.queue.new_task("remove", post.author, post.post_id, post.created_at, batch, now))

    # -- background work ----------------------------------------------------------------------
    def apply(self, task: FanoutTask) -> int:
        """Apply one task (the worker's handler). Returns timeline entries written or removed."""
        done = 0
        if task.kind == "push":
            key = (task.created_at, task.post_id)
            if self.store.get(task.post_id) is None:
                self.deleted_skips += len(task.users)
                return 0
            for user in task.users:
                if self.check_edge_on_write and not self.graph.is_following(user, task.author):
                    self.edge_skips += 1
                    continue
                before = self.cache.stats.writes
                self.cache.insert(user, key)
                if self.cache.stats.writes > before:
                    done += 1
                    if self.on_write is not None:
                        self.on_write(task, user)
        elif task.kind == "backfill":
            user = task.users[0]
            if self.graph.is_following(user, task.author):
                for post in self.store.recent(task.author, self.cache.max_len):
                    done += self.cache.insert(user, post.key())
        elif task.kind == "remove":
            for user in task.users:
                done += self.cache.remove_post(user, (task.created_at, task.post_id))
        else:
            raise ValueError(f"unknown task kind {task.kind!r}")
        self._sync_counters()
        return done

    def drain(self, max_tasks: int | None = None) -> int:
        """Run the workers until the queue is empty (or ``max_tasks`` ran). Returns tasks completed.

        A :class:`WorkerCrash` leaves its task in flight; it is redelivered
        and processed again, which the idempotent inserts make harmless.
        """
        completed = 0
        progress = True
        while progress and (max_tasks is None or completed < max_tasks):
            progress = False
            for worker in self.workers:
                polled = worker.next_task()
                if polled is None:
                    continue
                progress = True
                try:
                    worker.run_task(*polled)
                    completed += 1
                except WorkerCrash:
                    self.crashes += 1
                    self.queue.redeliver(polled[0])
                if max_tasks is not None and completed >= max_tasks:
                    break
        return completed

    # -- reads ------------------------------------------------------------------------------
    def _pull_one(self, author: str, limit: int, as_of: int | None) -> list[Post]:
        self.pulled_reads += 1
        if self.hot is None:
            return self._pull([author], limit, as_of)[0]

        def load(depth: int) -> list[Post]:
            self.counters.timeline_reads += 1
            return self.store.recent(author, depth)

        posts = [p for p in self.hot.get(author, load) if (as_of is None or p.created_at <= as_of)
                 and self.store.get(p.post_id) is not None]
        if len(posts) < limit and self.store.timeline_length(author) > self.hot.depth:
            return self._pull([author], limit, as_of)[0]  # deeper than the hot copy: go to the store
        # Audit for the metric only (in production a sampled comparison): is the store newer?
        # Called through the class so the load test's per-author read counter does not count it.
        newest = PostStore.recent(self.store, author, 1, as_of)
        if newest and (not posts or newest[0].post_id != posts[0].post_id):
            self.hot_stale_reads += 1
        self.counters.posts_scanned += len(posts[:limit])
        return posts[:limit]

    def read(self, user: str, limit: int, as_of: int | None = None) -> list[Post]:
        """Cached timeline (rebuilt on a miss) merged with pulled authors, newest first."""
        self.counters.cache_reads += 1
        keys = self.cache.get(user, None, as_of)
        if keys is None:
            self.rebuild(user)
            keys = self.cache.get(user, None, as_of) or []
        cached: list[Post] = []
        for _, post_id in keys:
            post = self.store.get(post_id)
            if post is None:
                continue  # deleted: the removal task has not reached this timeline yet
            if self.filter_on_read and post.author != user and not self.graph.is_following(user, post.author):
                self.filtered_on_read += 1
                continue
            cached.append(post)
            if len(cached) == limit:
                break
        pulled = [a for a in [user, *self.graph.following(user)] if a in self._pulled]
        lists = [self._pull_one(a, limit, as_of) for a in pulled]
        return merge_newest([cached, *lists], limit)
