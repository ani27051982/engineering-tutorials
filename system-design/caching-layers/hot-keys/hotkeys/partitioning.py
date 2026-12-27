"""Partitioning: what consistent hashing does for a hot key, and what it cannot do.

:class:`HashRing` places each shard at ``vnodes`` points on a 64-bit ring and
gives a key to the first point clockwise from the key's hash. More virtual
nodes spread *keys* evenly over the shards and move only about ``1/n`` of
them when a shard joins. None of that helps a single hot key: one key hashes
to one point, so it lives on exactly one shard however many virtual nodes
there are. Bounded-load consistent hashing (:func:`bounded_load_assign`)
moves a key away from an overloaded shard, but it moves the *whole* key, so
the overload just lands on the next shard.

The fix is to stop treating the hot key as one key. :func:`copy_name` turns
``key`` into ``key#0 .. key#N-1``; each copy hashes to its own place on the
ring, so reads spread over up to ``N`` shards. :class:`AdaptiveSplitter`
picks ``N`` from the measured heat, grows it at once when the heat rises and
shrinks it only after the heat has stayed low (hysteresis plus a hold time),
so the copy count follows a burst without flapping.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import bisect
import math
from collections import defaultdict

from hotkeys.detection import hash_pair

#: Keys whose place on the ring is remembered; keys come from clients, so the memo must not grow with them.
MEMO_KEYS = 50_000


def forget_oldest(d: dict, limit: int = 10_000) -> None:
    """Drop the oldest entries of a per-key book-keeping dict beyond ``limit`` (dicts keep insertion order)."""
    while len(d) > limit:
        del d[next(iter(d))]


def ring_hash(s: str) -> int:
    """64-bit position of ``s`` on the ring (BLAKE2b, stable across processes)."""
    return hash_pair(s, 7)[0]


def copy_name(key: str, index: int, copies: int) -> str:
    """The cache key of copy ``index``: the plain key when there is one copy, else ``key#index``."""
    return key if copies <= 1 else f"{key}#{index}"


class HashRing:
    """Consistent hashing with virtual nodes."""

    def __init__(self, shards: list[str], vnodes: int = 64) -> None:
        """Place every shard at ``vnodes`` points."""
        if not shards or vnodes < 1:
            raise ValueError("need at least one shard and one virtual node")
        self.vnodes = vnodes
        self.shards: list[str] = []
        self._points: list[int] = []
        self._owners: list[str] = []
        self._cache: dict[str, str] = {}
        self._succ: dict[str, list[str]] = {}
        for shard in shards:
            self.add(shard)

    def add(self, shard: str) -> None:
        """Add a shard at ``vnodes`` new points (keys after them move to it)."""
        if shard in self.shards:
            raise ValueError(f"{shard} is already on the ring")
        self.shards.append(shard)
        for i in range(self.vnodes):
            p = ring_hash(f"{shard}/vn{i}")
            at = bisect.bisect_left(self._points, p)
            self._points.insert(at, p)
            self._owners.insert(at, shard)
        self._cache.clear()
        self._succ.clear()

    def owner(self, key: str) -> str:
        """The shard that owns ``key`` (memoised: the ring only changes in ``add``)."""
        shard = self._cache.get(key)
        if shard is None:
            at = bisect.bisect_right(self._points, ring_hash(key)) % len(self._points)
            shard = self._cache[key] = self._owners[at]
            forget_oldest(self._cache, MEMO_KEYS)
        return shard

    def successors(self, key: str) -> list[str]:
        """Every shard in ring order starting at ``key``'s owner (each shard once; memoised)."""
        cached = self._succ.get(key)
        if cached is not None:
            return cached
        start = bisect.bisect_right(self._points, ring_hash(key))
        out: list[str] = []
        for i in range(len(self._points)):
            shard = self._owners[(start + i) % len(self._points)]
            if shard not in out:
                out.append(shard)
                if len(out) == len(self.shards):
                    break
        self._succ[key] = out
        forget_oldest(self._succ, MEMO_KEYS)
        return out


def copy_owner(ring: HashRing, key: str, index: int, copies: int, spread: str = "successors") -> str:
    """The shard of copy ``index`` of ``key``.

    ``spread="hash"`` hashes ``key#index`` like any other key, so two copies
    can land on the same shard (with 8 copies on 16 shards, usually one or two
    shards get two). ``spread="successors"`` puts copy ``i`` on the ``i``-th
    distinct shard clockwise from the key, so ``N`` copies always use ``N``
    different shards (``N`` at most the number of shards).
    """
    if copies <= 1:
        return ring.owner(key)
    if spread == "hash":
        return ring.owner(copy_name(key, index, copies))
    if spread != "successors":
        raise ValueError("spread must be 'successors' or 'hash'")
    succ = ring.successors(key)
    return succ[index % len(succ)]


def load_per_shard(ring: HashRing, rates: dict[str, float]) -> dict[str, float]:
    """Requests per second each shard receives when key ``k`` gets ``rates[k]``."""
    load = {s: 0.0 for s in ring.shards}
    for key, rate in rates.items():
        load[ring.owner(key)] += rate
    return load


def keys_per_shard(ring: HashRing, keys: list[str]) -> dict[str, int]:
    """How many of ``keys`` each shard owns."""
    count = {s: 0 for s in ring.shards}
    for key in keys:
        count[ring.owner(key)] += 1
    return count


def bounded_load_assign(ring: HashRing, rates: dict[str, float], factor: float = 1.25) -> dict[str, float]:
    """Bounded-load consistent hashing (Mirrokni, Thorup and Zadimoghaddam, 2018) on request rates.

    No shard may take more than ``factor`` times the mean load; a key whose
    owner is full goes to the next shard clockwise with room. Keys are placed
    heaviest first. A key heavier than the bound still goes somewhere whole:
    it cannot be split, so the shard that takes it is overloaded anyway.
    """
    bound = factor * sum(rates.values()) / len(ring.shards)
    load = {s: 0.0 for s in ring.shards}
    for key, rate in sorted(rates.items(), key=lambda kv: (-kv[1], kv[0])):
        for shard in ring.successors(key):
            if load[shard] + rate <= bound:
                load[shard] += rate
                break
        else:  # nobody has room: it lands on the least loaded shard, whole
            shard = min(load, key=lambda s: (load[s], s))
            load[shard] += rate
    return load


def split_load(ring: HashRing, rates: dict[str, float], split: dict[str, int],
               spread: str = "successors") -> dict[str, float]:
    """Load per shard when key ``k`` is read evenly from ``split[k]`` copies (``key#0 .. key#N-1``)."""
    load = {s: 0.0 for s in ring.shards}
    for key, rate in rates.items():
        n = split.get(key, 1)
        for i in range(n):
            load[copy_owner(ring, key, i, n, spread)] += rate / n
    return load


def imbalance(load: dict[str, float]) -> float:
    """Max over mean: 1.0 is perfectly even."""
    mean = sum(load.values()) / len(load)
    return max(load.values()) / mean if mean else 0.0


class AdaptiveSplitter:
    """Chooses how many copies each hot key gets, and changes it as the heat changes.

    ``needed(rate)`` is the number of copies that keeps each copy's shard at
    ``target`` of its capacity: ``ceil(rate / (target * capacity))``, between 1
    and ``max_copies``. Growing happens at once (an overloaded shard cannot
    wait). Shrinking waits until ``needed`` has dropped to at most half of the
    current count *and* the count has been held for ``hold_ms``; without that
    a key whose heat sits near a boundary would be split and merged on every
    evaluation. The dropped copies stay on their nodes until their TTL, so a
    write has to delete them as well (:meth:`recent_copies` says how many
    there can be), and a copy that comes back after a write starts cold.
    """

    def __init__(self, capacity_per_s: float, *, target: float = 0.5, max_copies: int = 16,
                 hold_ms: float = 2_000, hysteresis: bool = True, copy_ttl_ms: float = 5_000) -> None:
        """Create a splitter with no split keys; ``copy_ttl_ms`` is how long a dropped copy stays on its node."""
        self.capacity_per_s = capacity_per_s
        self.target = target
        self.max_copies = max_copies
        self.hold_ms = hold_ms
        self.hysteresis = hysteresis
        self.copy_ttl_ms = copy_ttl_ms
        self._copies: dict[str, int] = {}
        self._changed_at: dict[str, float] = {}
        self._dropped: dict[str, tuple[int, float]] = {}  # key -> (count before the shrink, when those copies expire)
        self.changes: dict[str, int] = defaultdict(int)

    def needed(self, rate_per_s: float) -> int:
        """Copies needed for ``rate_per_s`` at the target utilisation."""
        return max(1, min(self.max_copies, math.ceil(rate_per_s / (self.target * self.capacity_per_s))))

    def copies(self, key: str) -> int:
        """Current number of copies of ``key`` (1 = not split)."""
        return self._copies.get(key, 1)

    def update(self, key: str, rate_per_s: float, now_ms: float) -> int:
        """Feed the latest rate estimate; returns the copy count to use from now on."""
        current, want = self.copies(key), self.needed(rate_per_s)
        if want > current:
            new = want
        elif want < current and (not self.hysteresis or (
                want <= current // 2 and now_ms - self._changed_at.get(key, -math.inf) >= self.hold_ms)):
            new = want
        else:
            new = current
        if new != current:
            self.changes[key] += 1
            forget_oldest(self.changes)
            if new < current:
                high = max(current, self.recent_copies(key, now_ms))
                self._dropped.pop(key, None)
                self._dropped[key] = (high, now_ms + self.copy_ttl_ms)
                forget_oldest(self._dropped)
            if new == 1:  # nothing left to shrink, so there is no hold time to remember
                self._copies.pop(key, None)
                self._changed_at.pop(key, None)
            else:
                self._copies[key] = new
                self._changed_at[key] = now_ms
        return new

    def recent_copies(self, key: str, now_ms: float) -> int:
        """The most copies ``key`` can still have on the nodes, dropped ones that have not expired included."""
        high, until = self._dropped.get(key, (0, 0.0))
        if high and until <= now_ms:
            del self._dropped[key]
            high = 0
        return max(high, self.copies(key))

    def split_keys(self) -> dict[str, int]:
        """Every key with more than one copy."""
        return dict(sorted(self._copies.items()))
