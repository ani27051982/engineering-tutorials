"""A timeline cache sharded by user ID, with bounded lists, lazy expiry and rebalancing.

At scale the feed caches of example 1 do not fit on one machine: 300 million
users times 800 post IDs is terabytes. So the cache is a cluster of nodes
(Redis or memcached in practice) and each user's *home timeline* lives on
exactly one node, chosen from the user ID:

* **Routing**: a consistent-hash ring with virtual nodes (:class:`HashRing`).
  Adding a node moves only about 1/N of the timelines; ``hash % N`` would
  move almost all of them, and a moved timeline is a cache miss.
* **Bounded length**: every timeline is a sorted list of ``(created_at,
  post_id)`` keys trimmed to ``max_len`` (``LPUSH`` + ``LTRIM`` in Redis).
  Nobody scrolls back 800 posts; older posts are read from the post store.
* **Only active users**: with ``ttl_ms`` set, a timeline nobody has read for
  that long expires (lazily, like a Redis ``EXPIRE``). Fan-out writes go only
  to timelines that exist (:meth:`ShardedTimelineCache.insert` never
  creates one), so the work and the memory are spent on people who will read
  them. The first read after an absence is a *miss* and the caller rebuilds
  the timeline from the post store; :meth:`newsfeed.scaled.ScaledFeed.warm`
  does that rebuild when the app opens, before the first feed request.
* **Node loss**: :meth:`ShardedTimelineCache.fail_shard` drops a node with
  everything on it. Its users miss and are rebuilt on the surviving nodes,
  which is the whole recovery: the post store is the source of truth.

Memory is estimated the way a capacity plan would: ``ENTRY_BYTES`` per cached
post ID plus ``TIMELINE_OVERHEAD_BYTES`` per timeline (key, list header,
expiry).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import bisect
import hashlib
from collections import OrderedDict
from collections.abc import Callable, Iterable
from dataclasses import asdict, dataclass

from newsfeed.clock import Clock, SystemClock

#: Bytes per cached entry: one 64-bit post ID (a Snowflake ID already carries its time).
ENTRY_BYTES = 8
#: Bytes per timeline: key, list header and expiry entry, as in a Redis list of IDs.
TIMELINE_OVERHEAD_BYTES = 96

Key = tuple[int, int]  # (created_at, post_id)


def stable_hash(text: str) -> int:
    """64-bit hash that is the same in every process (Python's ``hash`` is salted per process)."""
    return int.from_bytes(hashlib.blake2b(text.encode(), digest_size=8).digest(), "big")


class HashRing:
    """Consistent hashing with ``vnodes`` points per node (ketama style)."""

    def __init__(self, nodes: Iterable[str] = (), vnodes: int = 64) -> None:
        """Place ``vnodes`` points for each node on a 64-bit ring."""
        if vnodes < 1:
            raise ValueError("vnodes must be at least 1")
        self.vnodes = vnodes
        self._points: list[int] = []
        self._owners: dict[int, str] = {}
        self._nodes: list[str] = []
        for node in nodes:
            self.add(node)

    @property
    def nodes(self) -> list[str]:
        """Nodes in the order they were added."""
        return list(self._nodes)

    def add(self, node: str) -> None:
        """Put ``node`` on the ring."""
        if node in self._nodes:
            raise ValueError(f"node {node!r} is already on the ring")
        self._nodes.append(node)
        for i in range(self.vnodes):
            point = stable_hash(f"{node}#{i}")
            self._owners[point] = node
            bisect.insort(self._points, point)

    def remove(self, node: str) -> None:
        """Take ``node`` off the ring; its keys go to the next node clockwise."""
        self._nodes.remove(node)
        dead = {p for p, n in self._owners.items() if n == node}
        self._points = [p for p in self._points if p not in dead]
        for p in dead:
            del self._owners[p]

    def owner(self, key: str) -> str:
        """The node that owns ``key``: the first point clockwise from its hash."""
        if not self._points:
            raise LookupError("the ring has no nodes")
        i = bisect.bisect_right(self._points, stable_hash(key))
        return self._owners[self._points[i % len(self._points)]]


@dataclass
class CacheStats:
    """What the cache did, for metrics and the load test."""

    hits: int = 0
    misses: int = 0
    writes: int = 0  # entries actually added by fan-out or backfill
    skipped: int = 0  # fan-out writes dropped because the user has no timeline (inactive)
    duplicates: int = 0  # writes of an entry already present (redelivered task): no-op
    trimmed: int = 0  # entries pushed off the end by the length bound
    rebuilds: int = 0  # timelines filled from the post store after a miss or warm-up
    expired: int = 0  # timelines dropped for inactivity
    removed: int = 0  # entries removed by unfollow or delete
    moved: int = 0  # timelines moved by a rebalance
    lost: int = 0  # timelines lost with a failed node

    def as_dict(self) -> dict[str, int]:
        """JSON-friendly form."""
        return asdict(self)


class TimelineShard:
    """One cache node: user -> sorted list of keys (newest last) and when it was last read."""

    def __init__(self, name: str) -> None:
        """An empty node called ``name``."""
        self.name = name
        self.timelines: dict[str, list[Key]] = {}
        self.last_read: dict[str, int] = {}
        self.writes = 0  # entries written to this node (for skew reports)

    def entries(self) -> int:
        """Cached entries on this node."""
        return sum(len(t) for t in self.timelines.values())


class ShardedTimelineCache:
    """Home timelines spread over shards by user ID. Not thread-safe: the service holds a lock."""

    def __init__(
        self,
        shards: int | Iterable[str] = 4,
        max_len: int = 800,
        ttl_ms: int | None = None,
        clock: Clock | None = None,
        vnodes: int = 64,
    ) -> None:
        """``shards`` nodes (a count or names); each timeline keeps its ``max_len`` newest keys.

        ``ttl_ms`` expires a timeline that has not been *read* for that long
        (None keeps timelines forever).
        """
        if max_len < 1:
            raise ValueError("max_len must be at least 1")
        names = [f"timeline-{i}" for i in range(shards)] if isinstance(shards, int) else list(shards)
        if not names:
            raise ValueError("need at least one shard")
        self.max_len = max_len
        self.ttl_ms = ttl_ms
        self.clock = clock or SystemClock()
        self.ring = HashRing(names, vnodes)
        self.shards: dict[str, TimelineShard] = {n: TimelineShard(n) for n in names}
        self.stats = CacheStats()
        self._route: dict[str, TimelineShard] = {}  # memo: hashing every fan-out write is wasted work

    # -- routing --------------------------------------------------------------------------
    def shard_for(self, user: str) -> TimelineShard:
        """The shard that owns ``user``'s timeline."""
        shard = self._route.get(user)
        if shard is None:
            shard = self.shards[self.ring.owner(user)]
            self._route[user] = shard
        return shard

    def _live(self, user: str) -> list[Key] | None:
        """The user's timeline if present and not expired (expiry is lazy, as in Redis)."""
        shard = self.shard_for(user)
        timeline = shard.timelines.get(user)
        if timeline is None:
            return None
        if self.ttl_ms is not None and self.clock.now_ms() - shard.last_read[user] > self.ttl_ms:
            del shard.timelines[user]
            del shard.last_read[user]
            self.stats.expired += 1
            return None
        return timeline

    def has(self, user: str) -> bool:
        """True if ``user`` has a live timeline (so fan-out will write to it)."""
        return self._live(user) is not None

    # -- writes ---------------------------------------------------------------------------
    def insert(self, user: str, key: Key) -> bool:
        """Add ``key`` to an *existing* timeline; False if the user has none (inactive or evicted).

        Idempotent: inserting a key that is already there is a no-op, so a
        fan-out task delivered twice (at-least-once queues do that after a
        worker crash) never duplicates a post.
        """
        timeline = self._live(user)
        if timeline is None:
            self.stats.skipped += 1
            return False
        i = len(timeline) if not timeline or key > timeline[-1] else bisect.bisect_left(timeline, key)
        if i < len(timeline) and timeline[i] == key:
            self.stats.duplicates += 1
            return True
        if len(timeline) >= self.max_len and i == 0:
            self.stats.trimmed += 1  # older than everything kept: it would be trimmed at once
            return True
        timeline.insert(i, key)
        self.stats.writes += 1
        self.shard_for(user).writes += 1
        if len(timeline) > self.max_len:
            del timeline[0]
            self.stats.trimmed += 1
        return True

    def put(self, user: str, keys: Iterable[Key]) -> None:
        """Create or replace ``user``'s timeline (a rebuild); keeps the ``max_len`` newest keys."""
        shard = self.shard_for(user)
        timeline = sorted(set(keys))[-self.max_len :]
        shard.timelines[user] = timeline
        shard.last_read[user] = self.clock.now_ms()
        self.stats.rebuilds += 1

    def remove(self, user: str, keep: Callable[[Key], bool]) -> int:
        """Remove the entries of ``user``'s timeline for which ``keep`` is False; return how many."""
        timeline = self._live(user)
        if not timeline:
            return 0
        kept = [k for k in timeline if keep(k)]
        removed = len(timeline) - len(kept)
        if removed:
            timeline[:] = kept
            self.stats.removed += removed
        return removed

    def remove_post(self, user: str, key: Key) -> bool:
        """Remove one entry (a deleted post); False if it was not cached."""
        timeline = self._live(user)
        if not timeline:
            return False
        i = bisect.bisect_left(timeline, key)
        if i < len(timeline) and timeline[i] == key:
            del timeline[i]
            self.stats.removed += 1
            return True
        return False

    def evict(self, user: str) -> bool:
        """Drop ``user``'s timeline (for tests and admin tools)."""
        shard = self.shard_for(user)
        shard.last_read.pop(user, None)
        return shard.timelines.pop(user, None) is not None

    # -- reads ----------------------------------------------------------------------------
    def get(self, user: str, limit: int | None = None, as_of: int | None = None) -> list[Key] | None:
        """Up to ``limit`` keys made at or before ``as_of``, newest first; None on a miss.

        A read refreshes the timeline's last-read time, so readers stay cached.
        """
        timeline = self._live(user)
        if timeline is None:
            self.stats.misses += 1
            return None
        self.stats.hits += 1
        self.shard_for(user).last_read[user] = self.clock.now_ms()
        end = len(timeline) if as_of is None else bisect.bisect_right(timeline, (as_of, float("inf")))
        start = 0 if limit is None else max(0, end - limit)
        return timeline[start:end][::-1]

    # -- cluster changes ------------------------------------------------------------------
    def add_shard(self, name: str) -> int:
        """Add a node and move the timelines it now owns; return how many moved.

        With consistent hashing only about 1/(N+1) of the timelines move, and
        they move with their data (a planned rebalance), so no reader misses.
        """
        if name in self.shards:
            raise ValueError(f"shard {name!r} already exists")
        self.ring.add(name)
        new = self.shards[name] = TimelineShard(name)
        self._route.clear()
        moved = 0
        for shard in list(self.shards.values()):
            if shard is new:
                continue
            for user in [u for u in shard.timelines if self.ring.owner(u) == name]:
                new.timelines[user] = shard.timelines.pop(user)
                new.last_read[user] = shard.last_read.pop(user)
                moved += 1
        self.stats.moved += moved
        return moved

    def fail_shard(self, name: str) -> int:
        """A node crashes: everything on it is gone and the ring routes around it. Returns timelines lost."""
        shard = self.shards.pop(name)
        self.ring.remove(name)
        self._route.clear()
        lost = len(shard.timelines)
        self.stats.lost += lost
        return lost

    # -- sizes ----------------------------------------------------------------------------
    def timelines(self) -> int:
        """Timelines currently stored (expired ones count until touched, as in Redis)."""
        return sum(len(s.timelines) for s in self.shards.values())

    def entries(self) -> int:
        """Cached post IDs over all timelines."""
        return sum(s.entries() for s in self.shards.values())

    def memory_bytes(self) -> int:
        """Estimated memory: IDs plus per-timeline overhead."""
        return self.entries() * ENTRY_BYTES + self.timelines() * TIMELINE_OVERHEAD_BYTES

    def length(self, user: str) -> int:
        """Entries cached for ``user`` (0 if none)."""
        return len(self._live(user) or [])

    def shard_writes(self) -> dict[str, int]:
        """Entries written per shard, for the skew report."""
        return {name: s.writes for name, s in self.shards.items()}


class HotTimelineCache:
    """A small read-through cache of *celebrity* author timelines, kept on each feed server.

    In the hybrid, every reader who follows a celebrity reads that
    celebrity's timeline from the post store on every refresh: one key
    (one shard of the post store) takes a large share of all reads. This
    L1 cache keeps the newest ``depth`` posts of a pulled author for ``ttl_ms``
    and answers from memory, so the post store sees one read per author per
    TTL per feed server instead of one per feed read.

    The price is freshness: a celebrity post can be up to ``ttl_ms`` late
    (``stale_reads`` counts reads that missed a post because of it; the load
    test measures it).
    """

    def __init__(self, ttl_ms: int, depth: int, clock: Clock) -> None:
        """Keep ``depth`` posts per author for ``ttl_ms``."""
        if ttl_ms < 1 or depth < 1:
            raise ValueError("ttl_ms and depth must be at least 1")
        self.ttl_ms = ttl_ms
        self.depth = depth
        self.clock = clock
        self._entries: OrderedDict[str, tuple[int, list]] = OrderedDict()
        self.hits = 0
        self.loads = 0

    def get(self, author: str, load: Callable[[int], list]) -> list:
        """The author's newest posts, from memory if fresh, else via ``load(depth)``."""
        now = self.clock.now_ms()
        entry = self._entries.get(author)
        if entry is not None and now - entry[0] < self.ttl_ms:
            self.hits += 1
            return entry[1]
        posts = load(self.depth)
        self.loads += 1
        self._entries[author] = (now, posts)
        return posts
