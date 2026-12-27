"""Stories: posts that disappear after 24 hours, with a TTL index.

* **TTL index.** Every story is also pushed on a min-heap ordered by
  ``expires_ms`` (what a database TTL index or a sorted set by expiry does).
  The sweeper pops expired entries in order, so it touches only what
  expired, never the whole table.
* **Expiry at read time.** The sweeper runs every minute or so and can fall
  behind (MongoDB's TTL monitor, for example, runs about once a minute and
  documents that expired documents may linger). A read therefore checks
  ``expires_ms > now`` itself: a sweeper that lags must never show a story
  older than 24 h (``test_bug_expired_story_shows_while_the_ttl_sweeper_lags``).
* **Who sees them.** The same rule as posts: the author, and followers who
  are not blocked; private accounts only to accepted followers.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import heapq
import threading
from dataclasses import dataclass

DAY_MS = 86_400_000


@dataclass
class Story:
    """A story row."""

    story_id: int
    author_id: int
    media_hash: str
    created_ms: int
    expires_ms: int


class StoryStore:
    """Stories by author plus a TTL heap. Thread-safe."""

    def __init__(self, ttl_ms: int = DAY_MS, check_on_read: bool = True) -> None:
        """``check_on_read=False`` reproduces relying on the sweeper alone."""
        self.ttl_ms = ttl_ms
        self.check_on_read = check_on_read
        self._by_author: dict[int, dict[int, Story]] = {}
        self._ttl: list[tuple[int, int, int]] = []  # (expires_ms, story_id, author)
        self._lock = threading.Lock()
        self.swept = 0

    def add(self, story_id: int, author: int, media_hash: str, now_ms: int) -> Story:
        """Store a story that expires ``ttl_ms`` after ``now_ms``."""
        s = Story(story_id, author, media_hash, now_ms, now_ms + self.ttl_ms)
        with self._lock:
            self._by_author.setdefault(author, {})[story_id] = s
            heapq.heappush(self._ttl, (s.expires_ms, story_id, author))
        return s

    def active(self, author: int, now_ms: int) -> list[Story]:
        """The author's stories that a reader may see now, oldest first."""
        with self._lock:
            stories = sorted(self._by_author.get(author, {}).values(), key=lambda s: s.story_id)
        if self.check_on_read:
            stories = [s for s in stories if s.expires_ms > now_ms]
        return stories

    def sweep(self, now_ms: int, limit: int = 100_000) -> list[Story]:
        """Delete expired stories in expiry order (at most ``limit``) and return them: their photos may go too."""
        gone: list[Story] = []
        with self._lock:
            while self._ttl and self._ttl[0][0] <= now_ms and len(gone) < limit:
                _, sid, author = heapq.heappop(self._ttl)
                story = self._by_author.get(author, {}).pop(sid, None)
                if story is not None:
                    gone.append(story)
            self.swept += len(gone)
        return gone

    def count(self) -> int:
        """Stories stored (expired ones the sweeper has not reached included)."""
        with self._lock:
            return sum(len(v) for v in self._by_author.values())
