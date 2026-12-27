"""The data every feed strategy shares: posts, authors' timelines and the follow graph.

* :class:`PostStore` is the source of truth for posts. Each author also has a
  *timeline* (their own posts, oldest first), which is what fan-out on read
  pulls from.
* :class:`FollowGraph` records who follows whom in both directions, because
  fan-out on write needs "followers of the author" and fan-out on read needs
  "accounts this reader follows".

Both use insertion-ordered dicts instead of sets: Python salts string hashes
per process, so iterating a ``set`` of user names would give a different
order on every run, and anything derived from that order (which follower is
written first, which timeline is read first) would not be reproducible.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import bisect
from dataclasses import dataclass

from newsfeed.clock import Clock, SequentialIds, SystemClock

#: Longest post accepted, in characters.
MAX_TEXT_LENGTH = 280
#: Longest user name accepted, in characters (names are keys in every index and cache).
MAX_USER_LENGTH = 100


@dataclass(frozen=True)
class Post:
    """One immutable post."""

    post_id: int
    author: str
    text: str
    created_at: int  # milliseconds

    def key(self) -> tuple[int, int]:
        """Sort key for "newest": time first, then ID for posts in the same millisecond."""
        return (self.created_at, self.post_id)

    def as_dict(self) -> dict:
        """JSON-friendly form."""
        return {"post_id": self.post_id, "author": self.author, "text": self.text, "created_at": self.created_at}


def _is_utf8(text: str) -> bool:
    """False for a lone surrogate (JSON ``"\\ud800"``): it cannot be hashed, stored or sent as UTF-8."""
    try:
        text.encode()
    except UnicodeEncodeError:
        return False
    return True


def check_user(name: str) -> None:
    """Raise ``ValueError`` unless ``name`` can be a user name. Called before anything is stored under it."""
    if not isinstance(name, str) or not name or "/" in name or not _is_utf8(name):
        raise ValueError(f"invalid user name {name!r:.120}")
    if len(name) > MAX_USER_LENGTH:
        raise ValueError(f"user name longer than {MAX_USER_LENGTH} characters")


class PostStore:
    """All posts by ID, plus one timeline (oldest first) per author."""

    def __init__(self, clock: Clock | None = None, ids: SequentialIds | None = None) -> None:
        """Stamp posts with ``clock`` and number them with ``ids``."""
        self.clock = clock or SystemClock()
        self.ids = ids or SequentialIds()
        self._posts: dict[int, Post] = {}
        self._timelines: dict[str, list[Post]] = {}

    def publish(self, author: str, text: str) -> Post:
        """Store a new post and return it. The caller then fans it out."""
        check_user(author)
        if not isinstance(text, str) or not text.strip():
            raise ValueError("a post needs some text")
        if len(text) > MAX_TEXT_LENGTH:
            raise ValueError(f"text longer than {MAX_TEXT_LENGTH} characters")
        if not _is_utf8(text):
            raise ValueError("the text is not valid Unicode")
        post = Post(self.ids.next_id(), author, text, self.clock.now_ms())
        timeline = self._timelines.setdefault(author, [])
        if timeline and post.key() < timeline[-1].key():
            # Appending keeps timelines sorted only if time never goes backwards.
            raise ValueError("clock went backwards: posts must be published in time order")
        timeline.append(post)
        self._posts[post.post_id] = post
        return post

    def get(self, post_id: int) -> Post | None:
        """Return the post with this ID, or None (never existed, or deleted)."""
        return self._posts.get(post_id)

    def delete(self, post_id: int) -> Post | None:
        """Delete a post; return it, or None if there was no such post.

        The store is the source of truth, so after this call no read path
        can show the post again: cached feeds may still hold its ID for a
        while (the removal fan-out is asynchronous in
        :class:`newsfeed.scaled.ScaledFeed`), but every read *hydrates* IDs
        through :meth:`get`, which now returns None. Deleting is therefore
        immediately visible even though cache clean-up is eventual.
        """
        post = self._posts.pop(post_id, None)
        if post is None:
            return None
        timeline = self._timelines[post.author]
        i = bisect.bisect_left(timeline, post.key(), key=Post.key)
        if i < len(timeline) and timeline[i].post_id == post_id:
            del timeline[i]
        return post

    def recent(self, author: str, limit: int, as_of: int | None = None) -> list[Post]:
        """The author's ``limit`` newest posts made at or before ``as_of``, newest first.

        Binary search finds the ``as_of`` cut, so this costs O(log n + limit)
        however long the timeline is.
        """
        timeline = self._timelines.get(author, [])
        end = len(timeline) if as_of is None else bisect.bisect_right(timeline, as_of, key=lambda p: p.created_at)
        return timeline[max(0, end - limit) : end][::-1]

    def timeline_length(self, author: str) -> int:
        """How many posts this author has made."""
        return len(self._timelines.get(author, []))

    def __len__(self) -> int:
        return len(self._posts)


class FollowGraph:
    """Directed follow edges, indexed both ways."""

    def __init__(self) -> None:
        """Start with nobody following anybody."""
        self._followers: dict[str, dict[str, None]] = {}
        self._following: dict[str, dict[str, None]] = {}

    def follow(self, follower: str, followee: str) -> bool:
        """Add an edge; False if it already existed."""
        check_user(follower)
        check_user(followee)
        if follower == followee:
            raise ValueError("users always see their own posts; they cannot follow themselves")
        targets = self._following.setdefault(follower, {})
        if followee in targets:
            return False
        targets[followee] = None
        self._followers.setdefault(followee, {})[follower] = None
        return True

    def unfollow(self, follower: str, followee: str) -> bool:
        """Remove an edge; False if there was none."""
        if followee not in self._following.get(follower, {}):
            return False
        del self._following[follower][followee]
        del self._followers[followee][follower]
        return True

    def followers(self, user: str) -> list[str]:
        """Who follows ``user``, in the order they followed."""
        return list(self._followers.get(user, {}))

    def following(self, user: str) -> list[str]:
        """Whom ``user`` follows, in the order they followed."""
        return list(self._following.get(user, {}))

    def follower_count(self, user: str) -> int:
        """Number of followers; the hybrid strategy compares it to its threshold."""
        return len(self._followers.get(user, {}))

    def is_following(self, follower: str, followee: str) -> bool:
        """True if the edge exists."""
        return followee in self._following.get(follower, {})

    def users(self) -> list[str]:
        """Every user that appears in an edge."""
        return list(dict.fromkeys([*self._following, *self._followers]))
