"""The feed service: the five examples working together, independent of HTTP.

Publishing a post stores it and hands it to the hybrid fan-out (example 3,
built from examples 1 and 2). Reading a feed asks the fan-out for the newest
``candidate_limit`` posts made at or before the snapshot time, ranks them
(example 4) and cuts one page with a cursor (example 5).

Ranking only the newest few hundred candidates is the usual two-stage shape:
a cheap *candidate generation* step bounds the work, then the more expensive
*ranking* step orders that small set.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import threading

from newsfeed.clock import Clock, SequentialIds, SystemClock
from newsfeed.hybrid import HybridFeed
from newsfeed.model import FollowGraph, Post, PostStore
from newsfeed.pagination import Cursor, Page, cursor_page
from newsfeed.ranking import AffinityStore, FeedRanker

#: Largest page a client may ask for.
MAX_PAGE = 100


class NewsFeedService:
    """Posts, follows, likes and ranked, paginated feeds. Thread-safe."""

    def __init__(
        self,
        clock: Clock | None = None,
        celebrity_threshold: int = 1_000,
        cache_size: int = 500,
        candidate_limit: int = 200,
        ranker: FeedRanker | None = None,
    ) -> None:
        """Wire the store, graph, hybrid fan-out and ranker together."""
        self.clock = clock or SystemClock()
        self.store = PostStore(self.clock, SequentialIds())
        self.graph = FollowGraph()
        self.fanout = HybridFeed(self.store, self.graph, celebrity_threshold, cache_size)
        self.ranker = ranker or FeedRanker(AffinityStore())
        self.candidate_limit = candidate_limit
        # One lock for the whole service: http.server runs each request on its own
        # thread, and a fan-out must not interleave with a read of the same cache.
        self._lock = threading.RLock()

    def publish(self, author: str, text: str) -> Post:
        """Store a post and fan it out."""
        with self._lock:
            post = self.store.publish(author, text)
            self.fanout.on_publish(post)
            return post

    def follow(self, follower: str, followee: str) -> bool:
        """Follow; False if already following."""
        with self._lock:
            added = self.graph.follow(follower, followee)
            if added:
                self.fanout.on_follow(follower, followee)
            return added

    def unfollow(self, follower: str, followee: str) -> bool:
        """Unfollow; False if not following."""
        with self._lock:
            removed = self.graph.unfollow(follower, followee)
            if removed:
                self.fanout.on_unfollow(follower, followee)
            return removed

    def like(self, user: str, post_id: int) -> int:
        """Record a like; it raises ``user``'s affinity for the post's author. Returns the new count."""
        with self._lock:
            post = self.store.get(post_id)
            if post is None:
                raise KeyError(post_id)
            return self.ranker.affinity.record(user, post.author)

    def feed(self, user: str, limit: int = 20, cursor: str | None = None) -> Page:
        """One page of ``user``'s ranked feed; pass ``next_cursor`` back for the next page."""
        if not 1 <= limit <= MAX_PAGE:
            raise ValueError(f"limit must be between 1 and {MAX_PAGE}")
        after = Cursor.decode(cursor) if cursor else None
        with self._lock:
            as_of = after.as_of if after else self.clock.now_ms()
            candidates = self.fanout.read(user, self.candidate_limit, as_of)
            ranked = self.ranker.rank(user, candidates, as_of)
            return cursor_page(ranked, limit, after, as_of)

    def stats(self) -> dict:
        """Counts for ``GET /stats``."""
        with self._lock:
            return {
                "posts": len(self.store),
                "users": len(self.graph.users()),
                "celebrity_threshold": self.fanout.celebrity_threshold,
                "pulled_authors": self.fanout.pulled_authors,
                "work": self.fanout.counters.as_dict(),
            }
