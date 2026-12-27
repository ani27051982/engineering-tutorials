"""Like counts at scale: the likes table is the truth, sharded counters are the fast path.

* **The truth** is one row per (post, user) in :class:`LikeStore`, with the
  user's latest intent and a version. Liking twice is one row, so a retried
  request never counts twice, and a recount from these rows repairs any
  counter drift.
* **Reordered like and unlike.** A user taps like, then unlike; the requests
  race and the unlike arrives first. Without a version the like lands last
  and the post stays liked. Each intent carries a version (the client's
  sequence number, or the stored version plus 1 when the client sends none,
  which is arrival order) and an older version is ignored.
* **Sharded counters.** One counter row per post is fine until a post goes
  viral: every like then waits for the same row lock. :class:`ShardedCounters`
  spreads a post's count over N rows (N = 1 normally, 16 once the post is
  hot, detected by its like rate) and adds them up in a periodic
  aggregation, every 5 s, into a cached total that readers use. Readers see
  a count up to one interval old, plus their own pending like (read your own
  like).
* **Approximate display.** Nobody needs "1,234,567 likes" exact on a feed
  card: :func:`approx_display` shows "1.2M" (rounded down, never up).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import threading

from photofeed.clock import Clock
from photofeed.sharding import stable_hash


def approx_display(n: int) -> str:
    """Compact count: 999, 1,234 -> "1.2K", 12,345 -> "12K", 1,234,567 -> "1.2M" (always rounded down)."""
    if n < 1_000:
        return str(n)
    for unit, size in (("B", 1_000_000_000), ("M", 1_000_000), ("K", 1_000)):
        if n >= size:
            whole = n // size
            if whole < 10:
                tenth = (n * 10 // size) % 10
                return f"{whole}.{tenth}{unit}" if tenth else f"{whole}{unit}"
            return f"{whole}{unit}"
    return str(n)


class LikeStore:
    """One row per (post, user): liked or not, and the version of that intent. Thread-safe."""

    def __init__(self, versioned: bool = True) -> None:
        """``versioned=False`` reproduces the reordering bug (last arrival wins)."""
        self.versioned = versioned
        self._rows: dict[tuple[int, int], tuple[bool, int]] = {}
        self._by_post: dict[int, set[int]] = {}
        self._lock = threading.Lock()
        self.stale_ignored = 0

    def apply(self, post_id: int, user_id: int, liked: bool, version: int) -> str:
        """Apply an intent: ``"changed"``, ``"unchanged"`` (same state again) or ``"stale"``."""
        with self._lock:
            cur = self._rows.get((post_id, user_id))
            if cur is not None and self.versioned and version <= cur[1]:
                self.stale_ignored += 1
                return "stale"
            was = cur[0] if cur else False
            self._rows[(post_id, user_id)] = (liked, max(version, cur[1]) if cur and self.versioned else version)
            users = self._by_post.setdefault(post_id, set())
            if liked:
                users.add(user_id)
            else:
                users.discard(user_id)
            return "changed" if was != liked else "unchanged"

    def liked(self, post_id: int, user_id: int) -> bool:
        """True if ``user_id`` likes ``post_id`` now."""
        with self._lock:
            cur = self._rows.get((post_id, user_id))
            return bool(cur and cur[0])

    def version(self, post_id: int, user_id: int) -> int:
        """The version of the last intent applied (0 if none)."""
        with self._lock:
            cur = self._rows.get((post_id, user_id))
            return cur[1] if cur else 0

    def count(self, post_id: int) -> int:
        """Exact recount from the rows (the repair job's source of truth)."""
        with self._lock:
            return len(self._by_post.get(post_id, ()))

    def users(self, post_id: int) -> list[int]:
        """Users who like ``post_id`` now, sorted."""
        with self._lock:
            return sorted(self._by_post.get(post_id, ()))


class ShardedCounters:
    """Per-post counters split over N rows, hot-post detection and periodic aggregation. Thread-safe."""

    def __init__(self, clock: Clock, base_shards: int = 1, hot_shards: int = 16, hot_rate_per_s: int = 50,
                 aggregate_interval_ms: int = 5_000, enabled: bool = True) -> None:
        """``enabled=False`` keeps every post on one row (the single-row baseline)."""
        self.clock = clock
        self.base_shards = base_shards
        self.hot_shards = hot_shards if enabled else base_shards
        self.hot_rate_per_s = hot_rate_per_s
        self.aggregate_interval_ms = aggregate_interval_ms
        self._shards: dict[int, list[int]] = {}
        self._window: dict[int, tuple[int, int]] = {}
        self._cached: dict[int, int] = {}
        self._pending: dict[int, dict[int, int]] = {}  # post -> user -> delta not yet aggregated
        self._dirty: set[int] = set()
        self._lock = threading.Lock()
        self.last_aggregate_ms = clock.now_ms()
        self.hot_posts: set[int] = set()
        self.row_writes = 0
        self.aggregations = 0
        self.shard_reads = 0

    def shard_count(self, post_id: int) -> int:
        """How many rows hold this post's count now."""
        with self._lock:
            return len(self._shards.get(post_id, ())) or self.base_shards

    def incr(self, post_id: int, user_id: int, delta: int) -> int:
        """Add ``delta`` to one row of ``post_id`` (chosen by the user); returns the row index."""
        now_s = self.clock.now_ms() // 1000
        with self._lock:
            rows = self._shards.setdefault(post_id, [0] * self.base_shards)
            start, n = self._window.get(post_id, (now_s, 0))
            n = n + 1 if start == now_s else 1
            self._window[post_id] = (now_s, n)
            if n > self.hot_rate_per_s and len(rows) < self.hot_shards:
                rows.extend([0] * (self.hot_shards - len(rows)))  # split: new rows start at 0, the sum is unchanged
                self.hot_posts.add(post_id)
            idx = stable_hash(f"{post_id}/{user_id}") % len(rows)
            rows[idx] += delta
            pend = self._pending.setdefault(post_id, {})
            pend[user_id] = pend.get(user_id, 0) + delta
            self._dirty.add(post_id)
            self.row_writes += 1
            return idx

    def exact(self, post_id: int) -> int:
        """Sum of the rows now (what aggregation would write)."""
        with self._lock:
            return sum(self._shards.get(post_id, ()))

    def cached(self, post_id: int, viewer: int | None = None) -> int:
        """The aggregated total, plus the viewer's own change since the last aggregation."""
        with self._lock:
            own = self._pending.get(post_id, {}).get(viewer, 0) if viewer is not None else 0
            return self._cached.get(post_id, 0) + own

    def due(self) -> bool:
        """True when an aggregation interval has passed."""
        return self.clock.now_ms() - self.last_aggregate_ms >= self.aggregate_interval_ms

    def aggregate(self) -> dict:
        """Sum the rows of every post that changed into the cached totals."""
        with self._lock:
            dirty = sorted(self._dirty)
            reads = 0
            for p in dirty:
                rows = self._shards.get(p, ())
                reads += len(rows)
                self._cached[p] = sum(rows)
                self._pending.pop(p, None)
            self._dirty.clear()
            self.last_aggregate_ms = self.clock.now_ms()
            self.aggregations += 1
            self.shard_reads += reads
        return {"posts": len(dirty), "rows_read": reads}

    def reconcile(self, post_id: int, truth: int) -> int:
        """Repair drift: put the difference to ``truth`` into row 0; returns the correction applied."""
        with self._lock:
            rows = self._shards.setdefault(post_id, [0] * self.base_shards)
            diff = truth - sum(rows)
            rows[0] += diff
            if diff:
                self._dirty.add(post_id)
            return diff
