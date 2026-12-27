"""Example 1: fan-out on write (push).

When someone posts, copy the post's ID into the feed cache of every follower
right away. Reading a feed is then one cache read, already in order.

Cost model, for an author with F followers and a reader who follows K accounts:

* publish: F + 1 cache writes (the author sees their own post too);
* read: 1 cache read, whatever K is.

Pick it when reads vastly outnumber writes and follower counts are modest,
which is most users of most social networks. It breaks down for celebrities:
one post by an account with 50 million followers means 50 million writes,
most of them to caches of people who will not open the app today.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from newsfeed.model import FollowGraph, Post, PostStore
from newsfeed.strategy import FeedCache, FeedStrategy, push_to


class PushFeed(FeedStrategy):
    """Precomputed feeds: all work at write time, reads are a cache lookup."""

    name = "push"

    def __init__(self, store: PostStore, graph: FollowGraph, cache_size: int = 500) -> None:
        """Keep at most ``cache_size`` post IDs per user (older ones fall off)."""
        super().__init__(store, graph)
        self.cache = FeedCache(store, cache_size, self.counters)

    def on_publish(self, post: Post) -> None:
        """Write the post ID into the author's and every follower's cache."""
        push_to(self.cache, [post.author, *self.graph.followers(post.author)], post)

    def on_follow(self, follower: str, followee: str) -> None:
        """Backfill: the new follower should see the followee's recent posts at once."""
        for post in self.store.recent(followee, self.cache.size):
            self.cache.insert(follower, post)

    def on_unfollow(self, follower: str, followee: str) -> None:
        """Remove the followee's posts that were already pushed into the cache.

        If those posts had filled the cache, older posts of the other
        followees were dropped for them: read those back from the store.
        """
        if self.cache.remove_author(follower, followee) and self.cache.truncated(follower):
            self.cache.refill(follower, [follower, *self.graph.following(follower)])

    def read(self, user: str, limit: int, as_of: int | None = None) -> list[Post]:
        """One cache read; the cache is already newest-first."""
        return self.cache.newest(user, limit, as_of)
