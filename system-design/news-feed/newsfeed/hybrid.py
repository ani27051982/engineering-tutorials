"""Example 3: the hybrid - push for most authors, pull for celebrities.

An author whose follower count is at or above ``celebrity_threshold`` is a
*celebrity*: their posts are not fanned out. Everyone else is pushed as in
example 1. A read merges the reader's cache with the timelines of the
celebrities they follow (usually a handful), as in example 2.

So a celebrity post costs 0 extra writes instead of millions, and a read
costs 1 cache read plus one timeline read per followed celebrity instead of
one per followee.

The subtle part is an author who crosses the threshold. Posts made while they
were a celebrity were never pushed, so if the read path only pulled from
authors who are celebrities *now*, those posts would vanish from feeds the
moment the author dropped below the threshold again. This class remembers
every author who ever published as a celebrity (``pulled_authors``) and keeps
pulling them; the merge drops the duplicates that appear when an author has
both pushed and pulled posts. (A production system would run a backfill job
to push those posts and forget the author again.)

The cache is bounded, so it can run out before the read is satisfied (a page
far down, or many posts deleted). A cache that has ever been full may miss
older posts, so such a read falls back to a pull over every followee (example 2).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from newsfeed.model import FollowGraph, Post, PostStore
from newsfeed.strategy import FeedCache, FeedStrategy, merge_newest, push_to


class HybridFeed(FeedStrategy):
    """Push for regular authors, pull for authors with many followers."""

    name = "hybrid"

    def __init__(
        self, store: PostStore, graph: FollowGraph, celebrity_threshold: int = 1_000, cache_size: int = 500
    ) -> None:
        """Authors with at least ``celebrity_threshold`` followers are pulled, not pushed."""
        if celebrity_threshold < 1:
            raise ValueError("celebrity_threshold must be at least 1")
        super().__init__(store, graph)
        self.celebrity_threshold = celebrity_threshold
        self.cache = FeedCache(store, cache_size, self.counters)
        self._pulled: dict[str, None] = {}  # ordered set of authors read at read time

    def is_celebrity(self, author: str) -> bool:
        """True if ``author`` currently has at least ``celebrity_threshold`` followers."""
        return self.graph.follower_count(author) >= self.celebrity_threshold

    @property
    def pulled_authors(self) -> list[str]:
        """Authors with at least one post that was not pushed."""
        return list(self._pulled)

    def on_publish(self, post: Post) -> None:
        """Push regular authors; just remember celebrities for the read path."""
        if self.is_celebrity(post.author):
            self._pulled[post.author] = None
        else:
            push_to(self.cache, [post.author, *self.graph.followers(post.author)], post)

    def on_follow(self, follower: str, followee: str) -> None:
        """Backfill only authors whose posts are pushed; pulled ones are read live."""
        if followee in self._pulled:
            return
        for post in self.store.recent(followee, self.cache.size):
            self.cache.insert(follower, post)

    def on_unfollow(self, follower: str, followee: str) -> None:
        """Remove pushed posts; pulled posts disappear because the edge is gone.

        Posts of other authors that the removed ones had squeezed out of the
        bounded cache are read back from the store.
        """
        if self.cache.remove_author(follower, followee) and self.cache.truncated(follower):
            authors = [follower, *self.graph.following(follower)]
            self.cache.refill(follower, [a for a in authors if a not in self._pulled])

    def read(self, user: str, limit: int, as_of: int | None = None) -> list[Post]:
        """Cache (pushed posts) merged with pulled timelines, duplicates removed."""
        cached = self.cache.newest(user, limit, as_of)
        authors = [user, *self.graph.following(user)]
        if len(cached) < limit and self.cache.truncated(user):
            return merge_newest(self._pull(authors, limit, as_of), limit)  # past the end of the cache
        pulled = [a for a in authors if a in self._pulled]
        return merge_newest([cached, *self._pull(pulled, limit, as_of)], limit)
