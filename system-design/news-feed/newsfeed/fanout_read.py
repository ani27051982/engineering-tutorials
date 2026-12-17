"""Example 2: fan-out on read (pull).

Store each post once, on its author's timeline, and do nothing else. When a
user opens their feed, fetch the recent posts of everyone they follow and
merge them, newest first.

Cost model, for an author with F followers and a reader who follows K accounts:

* publish: 0 extra writes, however large F is;
* read: K + 1 timeline reads and a K-way merge of up to ``limit`` posts each.

Pick it when writes are expensive to fan out (celebrities, very large
follower counts) or most feeds are rarely read. The price is read latency:
a reader who follows 2,000 accounts triggers 2,000 timeline fetches on every
refresh, which is why pure pull is rare for home feeds.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from newsfeed.model import Post
from newsfeed.strategy import FeedStrategy, merge_newest


class PullFeed(FeedStrategy):
    """No precomputation: every read merges the followees' timelines."""

    name = "pull"

    def on_publish(self, post: Post) -> None:
        """Nothing to do: the post is already on its author's timeline."""

    def read(self, user: str, limit: int, as_of: int | None = None) -> list[Post]:
        """Merge the reader's own timeline with every followee's, newest first.

        Each timeline only needs its ``limit`` newest posts: the merged top
        ``limit`` can never contain an older post from any single author.
        """
        authors = [user, *self.graph.following(user)]
        return merge_newest(self._pull(authors, limit, as_of), limit)
