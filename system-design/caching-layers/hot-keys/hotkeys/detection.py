"""Finding the hot keys: Count-Min Sketch, Space-Saving top-k and a sliding window.

A cache shard serves thousands of keys a second and cannot keep an exact
counter per key (that is a second copy of the key space). It needs to answer
one question cheaply: "which keys are taking a big share of *my* capacity
right now?" Three small structures answer it together:

* :class:`CountMinSketch` estimates how often any key was seen, in fixed
  memory (``depth`` rows of ``width`` counters). It never under-counts; it
  over-counts by at most ``e / width`` of the total with probability
  ``1 - exp(-depth)``.
* :class:`SpaceSaving` (Metwally, Agrawal and El Abbadi, 2005) keeps the ``k``
  heaviest keys in a min-heap. Any key that is more than ``1/k`` of the
  stream is guaranteed to be in it. It gives the *candidates*; the sketch
  gives their counts.
* :class:`HotKeyDetector` samples requests (``sample_rate``), splits time into
  buckets that form a sliding window, and calls a key hot when its estimated
  rate is above a fraction of the node's capacity (``threshold``). A key stops
  being hot only below ``cool_ratio`` of that threshold (hysteresis), so a key
  near the line does not flap on and off.

Every hash is computed with BLAKE2b and a fixed seed, never Python's
``hash()``, which changes between processes and would make the tests and the
golden files differ from run to run.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import hashlib
import heapq
import math
import random
from dataclasses import dataclass

from hotkeys.clock import Clock


def hash_pair(key: str, seed: int = 0) -> tuple[int, int]:
    """Two independent 64-bit hashes of ``key`` (BLAKE2b, seeded, stable across processes)."""
    digest = hashlib.blake2b(key.encode(), digest_size=16, salt=seed.to_bytes(16, "big")).digest()
    return int.from_bytes(digest[:8], "big"), int.from_bytes(digest[8:], "big") | 1


class CountMinSketch:
    """Approximate counts in ``depth x width`` counters (Cormode and Muthukrishnan, 2005).

    Row ``i`` uses the column ``(h1 + i * h2) mod width`` (double hashing, so
    one BLAKE2b call serves every row). ``estimate`` is the minimum over the
    rows: collisions only add, so the smallest counter is the closest.
    """

    def __init__(self, width: int = 1024, depth: int = 4, seed: int = 0) -> None:
        """Create an empty sketch; ``memory_bytes`` assumes 4-byte counters."""
        if width < 1 or depth < 1:
            raise ValueError("width and depth must be at least 1")
        self.width, self.depth, self.seed = width, depth, seed
        self.rows = [[0] * width for _ in range(depth)]
        self.total = 0

    @classmethod
    def for_error(cls, epsilon: float, delta: float, seed: int = 0) -> CountMinSketch:
        """Size a sketch so that ``estimate <= true + epsilon * total`` with probability ``1 - delta``."""
        return cls(math.ceil(math.e / epsilon), math.ceil(math.log(1 / delta)), seed)

    def _columns(self, key: str) -> list[int]:
        h1, h2 = hash_pair(key, self.seed)
        return [(h1 + i * h2) % self.width for i in range(self.depth)]

    def add(self, key: str, count: int = 1) -> None:
        """Count ``key`` ``count`` more times."""
        for row, col in zip(self.rows, self._columns(key)):
            row[col] += count
        self.total += count

    def estimate(self, key: str) -> int:
        """An upper bound on how often ``key`` was added (exact when nothing collided)."""
        return min(row[col] for row, col in zip(self.rows, self._columns(key)))

    def clear(self) -> None:
        """Reset every counter (used when a window bucket is reused)."""
        for row in self.rows:
            row[:] = [0] * self.width
        self.total = 0

    @property
    def memory_bytes(self) -> int:
        """Counter memory, at 4 bytes per counter."""
        return self.width * self.depth * 4


class SpaceSaving:
    """The ``k`` heaviest keys of a stream in O(k) memory (the Space-Saving algorithm).

    A new key, when all ``k`` slots are taken, evicts the key with the smallest
    count and *inherits* that count (recorded as its ``error``). So counts are
    over-estimates by at most ``error``, and every key whose true count is
    above ``total / k`` is guaranteed to be monitored. The minimum is found
    with a heap of ``(count, version, key)``; stale heap entries (a count that
    has grown since) are skipped lazily.
    """

    def __init__(self, k: int = 32) -> None:
        """Monitor at most ``k`` keys."""
        if k < 1:
            raise ValueError("k must be at least 1")
        self.k = k
        self.counts: dict[str, list[int]] = {}  # key -> [count, error, version]
        self._heap: list[tuple[int, int, str]] = []
        self._version = 0
        self.total = 0

    def _push(self, key: str) -> None:
        self._version += 1
        entry = self.counts[key]
        entry[2] = self._version
        heapq.heappush(self._heap, (entry[0], self._version, key))
        if len(self._heap) > 8 * self.k:  # drop stale entries now and then
            self._heap = [(c[0], c[2], k) for k, c in self.counts.items()]
            heapq.heapify(self._heap)

    def _pop_min(self) -> tuple[str, int]:
        while True:
            count, version, key = heapq.heappop(self._heap)
            entry = self.counts.get(key)
            if entry is not None and entry[2] == version:
                return key, count

    def offer(self, key: str, count: int = 1) -> None:
        """Count ``key`` ``count`` more times."""
        self.total += count
        entry = self.counts.get(key)
        if entry is not None:
            entry[0] += count
        elif len(self.counts) < self.k:
            self.counts[key] = [count, 0, 0]
        else:
            evicted, floor = self._pop_min()
            del self.counts[evicted]
            self.counts[key] = [floor + count, floor, 0]
        self._push(key)

    def top(self, n: int | None = None) -> list[tuple[str, int, int]]:
        """``[(key, count, error), ...]`` heaviest first (ties by key, so the order is stable)."""
        items = sorted(((k, c[0], c[1]) for k, c in self.counts.items()), key=lambda t: (-t[1], t[0]))
        return items if n is None else items[:n]

    def guaranteed(self, n: int | None = None) -> list[str]:
        """Keys whose count minus error still beats the next key's count: surely in the true top."""
        items = self.top()
        out = []
        for i, (key, count, error) in enumerate(items[: n or len(items)]):
            following = items[i + 1][1] if i + 1 < len(items) else 0
            if count - error >= following:
                out.append(key)
        return out

    def clear(self) -> None:
        """Forget everything (used when a window bucket is reused)."""
        self.counts.clear()
        self._heap.clear()
        self.total = 0

    @property
    def memory_bytes(self) -> int:
        """Rough memory: about 64 bytes per monitored key (key, count, error, heap entry)."""
        return 64 * self.k


@dataclass
class HotKey:
    """One key the detector currently calls hot."""

    key: str
    rate_per_s: float
    since_ms: float

    def view(self) -> dict:
        """JSON-ready form."""
        return {"key": self.key, "rate_per_s": round(self.rate_per_s, 1), "since_ms": self.since_ms}


class HotKeyDetector:
    """Per-node hot-key detection on a sliding window of sampled requests.

    The window (``window_ms``) is ``buckets`` buckets; each bucket has its own
    Count-Min Sketch and Space-Saving summary. A request is sampled with
    probability ``sample_rate`` (a seeded RNG, so runs repeat). ``evaluate``
    takes the union of every bucket's top-k as candidates, sums their sketch
    estimates over the window, scales by ``1 / sample_rate`` to a rate per
    second, and compares it with ``threshold * capacity_per_s``.

    The detection latency is the time for the window to hold enough of the
    new key: about ``threshold * capacity / rate * window`` plus one
    evaluation interval. A short window detects sooner and is noisier; a low
    sample rate costs less and needs more requests before it is sure.
    """

    def __init__(self, capacity_per_s: float, clock: Clock, *, threshold: float = 0.2, sample_rate: float = 0.1,
                 window_ms: float = 1_000, buckets: int = 5, width: int = 1024, depth: int = 4, k: int = 32,
                 cool_ratio: float = 0.5, seed: int = 0) -> None:
        """``threshold`` is a fraction of ``capacity_per_s``; ``cool_ratio`` sets the hysteresis."""
        if not 0 < sample_rate <= 1:
            raise ValueError("sample_rate must be in (0, 1]")
        if not 0 < cool_ratio <= 1:
            raise ValueError("cool_ratio must be in (0, 1]")
        self.capacity_per_s = capacity_per_s
        self.clock = clock
        self.threshold = threshold
        self.sample_rate = sample_rate
        self.window_ms = window_ms
        self.bucket_ms = window_ms / buckets
        self.cool_ratio = cool_ratio
        self._rng = random.Random(seed)
        self._sketches = [CountMinSketch(width, depth, seed) for _ in range(buckets)]
        self._tops = [SpaceSaving(k) for _ in range(buckets)]
        self._bucket_ids = [-1] * buckets
        self.hot: dict[str, HotKey] = {}
        self.seen = 0
        self.sampled = 0

    @property
    def hot_rate(self) -> float:
        """The rate (requests per second) above which a key becomes hot."""
        return self.threshold * self.capacity_per_s

    def _slot(self, now: float) -> int:
        bucket_id = int(now // self.bucket_ms)
        slot = bucket_id % len(self._sketches)
        if self._bucket_ids[slot] != bucket_id:  # the bucket left the window: reuse it
            self._sketches[slot].clear()
            self._tops[slot].clear()
            self._bucket_ids[slot] = bucket_id
        return slot

    def _live_slots(self, now: float) -> list[int]:
        current = int(now // self.bucket_ms)
        n = len(self._sketches)
        return [s for s in range(n) if current - n < self._bucket_ids[s] <= current]

    def record(self, key: str) -> bool:
        """Offer one request for ``key``; returns True when it was sampled."""
        self.seen += 1
        if self.sample_rate < 1 and self._rng.random() >= self.sample_rate:
            return False
        self.sampled += 1
        slot = self._slot(self.clock.now_ms())
        self._sketches[slot].add(key)
        self._tops[slot].offer(key)
        return True

    def estimate_rate(self, key: str) -> float:
        """Estimated requests per second for ``key``: the window's count, unsampled, over ``window_ms``.

        The window is the current bucket plus the ``buckets - 1`` before it, so
        just after a bucket boundary it holds one bucket less than
        ``window_ms`` of requests and reads up to ``1 / buckets`` low. That
        errs towards calling a key hot later, never towards a false alarm.
        """
        slots = self._live_slots(self.clock.now_ms())
        count = sum(self._sketches[s].estimate(key) for s in slots)
        return count / self.sample_rate / (self.window_ms / 1000)

    def candidates(self) -> list[str]:
        """Every key in some bucket's top-k, sorted."""
        slots = self._live_slots(self.clock.now_ms())
        return sorted({key for s in slots for key in self._tops[s].counts})

    def top(self, n: int = 10) -> list[tuple[str, float]]:
        """The ``n`` candidates with the highest estimated rate: ``[(key, rate_per_s), ...]``."""
        rates = [(key, self.estimate_rate(key)) for key in self.candidates()]
        rates.sort(key=lambda t: (-t[1], t[0]))
        return rates[:n]

    def evaluate(self) -> tuple[list[HotKey], list[str]]:
        """Update the hot set; returns ``(newly_hot, cooled)``."""
        now = self.clock.now_ms()
        hot_line, cool_line = self.hot_rate, self.hot_rate * self.cool_ratio
        newly: list[HotKey] = []
        keys = set(self.candidates()) | set(self.hot)
        cooled = []
        for key in sorted(keys):
            rate = self.estimate_rate(key)
            if key in self.hot:
                if rate < cool_line:
                    cooled.append(key)
                    del self.hot[key]
                else:
                    self.hot[key].rate_per_s = rate
            elif rate >= hot_line:
                self.hot[key] = HotKey(key, rate, now)
                newly.append(self.hot[key])
        return newly, cooled

    @property
    def memory_bytes(self) -> int:
        """Memory of every bucket's sketch and top-k."""
        return sum(s.memory_bytes for s in self._sketches) + sum(t.memory_bytes for t in self._tops)
