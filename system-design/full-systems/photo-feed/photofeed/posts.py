"""Posts and comments: rows partitioned by author (posts) and by post (comments).

Data model:

==============  ==========================================  ===================================
table           key and columns                             partition, indexes
==============  ==========================================  ===================================
posts           post_id (Snowflake) -> author_id,           author's logical shard (in the id);
                upload_id, caption, status, media_hash,     index (author_id, post_id DESC) is
                created_ms, deleted, delivery               the author's timeline
post_idem       (author_id, idempotency_key) -> post_id     author's shard; a retried
                                                            ``POST /posts`` returns the first post
media           content_hash -> variants, refs (post and    hash of the content
                story ids that use the photo)
comments        (post_id, comment_id) -> user_id, text      the post's logical shard, so a post
                                                            and its comments are one shard read
likes           (post_id, user_id) -> liked, version        post's shard (see counters.py)
==============  ==========================================  ===================================

A post is created in ``processing`` state, visible only to its author (read
your own post), and becomes ``ready`` when its variants exist; only then is
it fanned out. ``failed`` means the upload could not be processed.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import bisect
import threading
from dataclasses import dataclass, field

from photofeed.ids import id_shard


@dataclass
class Post:
    """A post row."""

    post_id: int
    author_id: int
    upload_id: str
    caption: str
    created_ms: int
    status: str = "processing"
    media_hash: str = ""
    deleted: bool = False
    delivery: str = ""  # "push" or "pull" once fanned out
    comment_count: int = 0
    error: str = ""
    ready_ms: int = 0  # when it became ready (0 before that)


@dataclass
class Comment:
    """A comment row."""

    comment_id: int
    post_id: int
    user_id: int
    text: str
    created_ms: int


@dataclass
class MediaRow:
    """One stored photo, shared by every post and story with the same content hash."""

    content_hash: str
    width: int
    height: int
    variants: dict[str, dict]
    refs: set[int] = field(default_factory=set)


class PostStore:
    """Posts, author timelines, idempotency keys, media rows and comments. Thread-safe."""

    def __init__(self) -> None:
        """Start empty."""
        self._posts: dict[int, Post] = {}
        self._timeline: dict[int, list[int]] = {}  # author -> post ids ascending
        self._idem: dict[tuple[int, str], int] = {}
        self.media: dict[str, MediaRow] = {}
        self._comments: dict[int, list[Comment]] = {}
        self._lock = threading.RLock()

    def insert(self, post: Post, idempotency_key: str | None = None) -> tuple[Post, bool]:
        """Insert a post; with a key already used by this author, return the first post and False."""
        with self._lock:
            if idempotency_key:
                first = self._idem.get((post.author_id, idempotency_key))
                if first is not None:
                    return self._posts[first], False
                self._idem[(post.author_id, idempotency_key)] = post.post_id
            self._posts[post.post_id] = post
            bisect.insort(self._timeline.setdefault(post.author_id, []), post.post_id)
            return post, True

    def lookup_idempotency(self, author: int, key: str) -> Post | None:
        """The post first created with this author's idempotency key, if any."""
        with self._lock:
            first = self._idem.get((author, key))
            return self._posts[first] if first is not None else None

    def get(self, post_id: int) -> Post | None:
        """A post by id (routed to ``id_shard(post_id)`` in a real deployment)."""
        with self._lock:
            return self._posts.get(post_id)

    def recent(self, author: int, limit: int = 20) -> list[int]:
        """The author's newest post ids, newest first (timeline index scan)."""
        with self._lock:
            return self._timeline.get(author, [])[-limit:][::-1] if limit > 0 else []

    def remove_from_timeline(self, post: Post) -> None:
        """Drop a deleted post from its author's timeline."""
        with self._lock:
            ids = self._timeline.get(post.author_id, [])
            i = bisect.bisect_left(ids, post.post_id)
            if i < len(ids) and ids[i] == post.post_id:
                ids.pop(i)

    def all_posts(self) -> list[Post]:
        """Every post, by id (for checks and the simulation)."""
        with self._lock:
            return [self._posts[k] for k in sorted(self._posts)]

    def add_comment(self, comment: Comment) -> None:
        """Append a comment and bump the post's count."""
        with self._lock:
            self._comments.setdefault(comment.post_id, []).append(comment)
            self._posts[comment.post_id].comment_count += 1

    def comments(self, post_id: int) -> list[Comment]:
        """Comments of a post, oldest first."""
        with self._lock:
            return list(self._comments.get(post_id, []))

    def rows_per_logical(self) -> dict[int, int]:
        """Post and comment rows per logical shard."""
        out: dict[int, int] = {}
        with self._lock:
            for pid in self._posts:
                out[id_shard(pid)] = out.get(id_shard(pid), 0) + 1 + len(self._comments.get(pid, ()))
        return out
