"""What every feed-building strategy has in common, and how their work is counted.

A strategy answers two events and one question:

* ``on_publish(post)``: a post was stored; do any write-time work.
* ``on_follow`` / ``on_unfollow``: the graph changed; fix up any cached feeds.
* ``read(user, limit, as_of)``: the reader's newest ``limit`` posts made at or
  before ``as_of``, newest first.

The three strategies return *the same posts* for the same history (an
integration test checks it), except that pure push ends at the ``size`` posts
its bounded cache holds. They differ only in when the work happens and how
much of it there is, which :class:`WorkCounters` records.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import bisect
import heapq
from abc import ABC, abstractmethod
from collections.abc import Iterable
from dataclasses import asdict, dataclass

from newsfeed.model import FollowGraph, Post, PostStore


@dataclass
class WorkCounters:
    """Units of work, so the strategies can be compared with numbers.

    * ``feed_writes``: entries written into some user's feed cache (fan-out on write).
    * ``cache_reads``: feed caches read (one per read with push or hybrid).
    * ``timeline_reads``: author timelines fetched at read time (fan-out on read), or to refill
      a cache after an unfollow.
    * ``posts_scanned``: posts taken from those timelines and merged.
    """

    feed_writes: int = 0
    cache_reads: int = 0
    timeline_reads: int = 0
    posts_scanned: int = 0

    def as_dict(self) -> dict[str, int]:
        """JSON-friendly form."""
        return asdict(self)


def merge_newest(lists: Iterable[list[Post]], limit: int) -> list[Post]:
    """K-way merge of newest-first lists into one newest-first list of at most ``limit``.

    A post can appear in more than one input (the hybrid strategy may find it
    both in the cache and in a pulled timeline), so duplicates are dropped by
    ID. ``heapq.merge`` keeps this O(total * log k) without sorting everything.
    """
    seen: set[int] = set()
    out: list[Post] = []
    for post in heapq.merge(*lists, key=Post.key, reverse=True):
        if post.post_id in seen:
            continue
        seen.add(post.post_id)
        out.append(post)
        if len(out) == limit:
            break
    return out


class FeedStrategy(ABC):
    """Base class: holds the shared store, graph and counters."""

    #: Short name used in reports and golden files.
    name = "strategy"

    def __init__(self, store: PostStore, graph: FollowGraph) -> None:
        """Build feeds from ``store`` for the edges in ``graph``."""
        self.store = store
        self.graph = graph
        self.counters = WorkCounters()

    @abstractmethod
    def on_publish(self, post: Post) -> None:
        """Called once after ``post`` is stored."""

    def on_follow(self, follower: str, followee: str) -> None:
        """Called after the graph gained ``follower -> followee``."""

    def on_unfollow(self, follower: str, followee: str) -> None:
        """Called after the graph lost ``follower -> followee``."""

    def on_delete(self, post: Post, followers: list[str]) -> None:
        """Called after ``post`` was deleted from the store (``followers`` of its author at that moment).

        The default does nothing: every read hydrates cached IDs through the
        store, so a deleted post is skipped anyway and its stale ID simply
        ages out of the bounded cache.
        """

    @abstractmethod
    def read(self, user: str, limit: int, as_of: int | None = None) -> list[Post]:
        """Return ``user``'s newest ``limit`` feed posts made at or before ``as_of``."""

    def _pull(self, authors: Iterable[str], limit: int, as_of: int | None) -> list[list[Post]]:
        """Fetch each author's recent timeline, counting the work."""
        lists = []
        for author in authors:
            posts = self.store.recent(author, limit, as_of)
            self.counters.timeline_reads += 1
            self.counters.posts_scanned += len(posts)
            lists.append(posts)
        return lists


class FeedCache:
    """Per-user feed caches: post keys kept sorted, newest at the end, bounded in size.

    Only ``(created_at, post_id)`` pairs are stored, never the post itself: a
    post is written once and only its ID is copied to every follower, which
    keeps a fan-out of a million entries cheap. (Twitter described the same
    choice in its public "Timelines at Scale" talk: timelines cached as IDs.)
    """

    def __init__(self, store: PostStore, size: int, counters: WorkCounters) -> None:
        """Each user's cache holds at most ``size`` entries."""
        if size < 1:
            raise ValueError("cache size must be at least 1")
        self.store = store
        self.size = size
        self.counters = counters
        self._feeds: dict[str, list[tuple[int, int]]] = {}
        self._truncated: set[str] = set()

    def truncated(self, user: str) -> bool:
        """True if ``user``'s cache may have dropped older posts: past its end there can be more in the store."""
        return user in self._truncated

    def refill(self, user: str, authors: Iterable[str]) -> None:
        """Replace ``user``'s cache by the newest stored posts of ``authors``.

        Needed after entries are removed from a cache that was full: the
        posts it dropped to stay within ``size`` belong back in it now, and
        only the post store still knows them.
        """
        lists = [self.store.recent(a, self.size) for a in authors]
        self.counters.timeline_reads += len(lists)
        old = set(self._feeds.get(user, []))
        feed = [p.key() for p in merge_newest(lists, self.size)][::-1]
        self._feeds[user] = feed
        self.counters.feed_writes += sum(1 for key in feed if key not in old)
        if len(feed) < self.size:
            self._truncated.discard(user)

    def insert(self, user: str, post: Post) -> None:
        """Add ``post`` to ``user``'s cache, dropping the oldest entry if it is full."""
        feed = self._feeds.setdefault(user, [])
        key = post.key()
        # New posts are almost always the newest, so the common case is an append.
        i = len(feed) if not feed or key > feed[-1] else bisect.bisect_left(feed, key)
        if i < len(feed) and feed[i] == key:
            return  # already cached (a backfill may meet a post that was pushed)
        feed.insert(i, key)
        self.counters.feed_writes += 1
        if len(feed) > self.size:
            del feed[0]  # the bound is what keeps a celebrity-heavy feed from growing forever
        if len(feed) == self.size:
            self._truncated.add(user)  # full (a backfill stops at ``size`` posts too)

    def remove_author(self, user: str, author: str) -> int:
        """Drop every cached post by ``author`` from ``user``'s cache; return how many."""
        feed = self._feeds.get(user, [])
        # A deleted post (get -> None) is dropped too: it can never be shown again.
        kept = [k for k in feed if (p := self.store.get(k[1])) is not None and p.author != author]
        removed = len(feed) - len(kept)
        if feed:
            self._feeds[user] = kept
        return removed

    def newest(self, user: str, limit: int, as_of: int | None) -> list[Post]:
        """Up to ``limit`` cached posts made at or before ``as_of``, newest first."""
        self.counters.cache_reads += 1
        out = []
        for created_at, post_id in reversed(self._feeds.get(user, [])):
            if as_of is not None and created_at > as_of:
                continue
            post = self.store.get(post_id)
            if post is None:
                continue  # deleted since it was pushed: hydration filters it out
            out.append(post)
            if len(out) == limit:
                break
        return out

    def length(self, user: str) -> int:
        """Entries currently cached for ``user``."""
        return len(self._feeds.get(user, []))


def push_to(cache: FeedCache, recipients: Iterable[str], post: Post) -> None:
    """Write one post into several caches (the fan-out itself)."""
    for user in recipients:
        cache.insert(user, post)

