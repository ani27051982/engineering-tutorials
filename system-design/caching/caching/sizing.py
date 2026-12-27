"""Sizing a cache: working set, hit ratio curve and memory per entry.

"How big should the cache be?" has a measurable answer:

1. **Working set.** How many distinct keys are touched in a time window,
   and how many of the hottest keys cover a target share of requests. A cache
   smaller than the hot set thrashes; one much larger than the working set
   wastes memory.
2. **Hit ratio curve (miss ratio curve).** Hit ratio as a function of cache
   size. For LRU it can be computed for *every* size in one pass over a trace
   with Mattson's stack algorithm (1970): the *stack distance* of an access
   is how many distinct keys were used since the previous access of the same
   key, counting the key itself. An LRU cache of size ``C`` hits exactly the
   accesses whose distance is at most ``C``. A Fenwick (binary indexed) tree makes each distance
   O(log n), so a million-request trace takes seconds. Other policies (LFU,
   TinyLFU) have no such shortcut and are simulated size by size.
3. **Memory per entry.** Key and value bytes plus the cache's own overhead
   (hash table slot, object headers, expiry, LRU links), rounded up to the
   allocator's size classes. The overhead more than doubles the size of a
   100-byte value.

For Zipf-like traffic the curve is close to a straight line in log(size):
every doubling of memory buys about the same number of points, until the
working set fits and the curve flattens. So size from the other end: decide
the miss rate the database can absorb (see :mod:`caching.simulation`), turn
it into a target hit ratio, and read the size off the curve.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import math
from collections import Counter
from collections.abc import Callable, Hashable, Iterable, Sequence


def working_set_sizes(trace: Sequence[Hashable], window: int) -> list[int]:
    """Distinct keys in each consecutive window of ``window`` requests."""
    if window <= 0:
        raise ValueError("window must be positive")
    return [len(set(trace[i:i + window])) for i in range(0, len(trace), window)]


def keys_for_share(trace: Iterable[Hashable], share: float) -> int:
    """Fewest hottest keys that together receive at least ``share`` of the requests."""
    if not 0.0 < share <= 1.0:
        raise ValueError("share must be in (0, 1]")
    counts = sorted(Counter(trace).values(), reverse=True)
    target = share * sum(counts)
    running = 0
    for n, c in enumerate(counts, start=1):
        running += c
        if running >= target - 1e-9:
            return n
    return len(counts)  # share <= 1 always reaches the total


class _Fenwick:
    """Binary indexed tree over positions 1..n: point update, prefix sum, both O(log n)."""

    def __init__(self, n: int) -> None:
        self.n = n
        self.tree = [0] * (n + 1)

    def add(self, i: int, delta: int) -> None:
        while i <= self.n:
            self.tree[i] += delta
            i += i & -i

    def prefix(self, i: int) -> int:
        total = 0
        while i > 0:
            total += self.tree[i]
            i -= i & -i
        return total


def stack_distances(trace: Sequence[Hashable]) -> list[int | None]:
    """LRU stack distance of every access (``None`` for the first access of a key).

    Distance 1 means the key was the most recently used one. The tree holds a
    1 at the position of each key's latest access, so the distinct keys used
    strictly between two accesses of ``k`` is a range sum.
    """
    tree = _Fenwick(len(trace))
    last: dict[Hashable, int] = {}
    out: list[int | None] = []
    for pos, key in enumerate(trace, start=1):
        prev = last.get(key)
        if prev is None:
            out.append(None)
        else:
            out.append(tree.prefix(pos - 1) - tree.prefix(prev) + 1)
            tree.add(prev, -1)
        tree.add(pos, 1)
        last[key] = pos
    return out


def lru_hit_ratio_curve(trace: Sequence[Hashable], sizes: Iterable[int]) -> dict[int, float]:
    """Hit ratio of an LRU cache of each size in ``sizes``, from one pass (Mattson)."""
    if not trace:
        return {size: 0.0 for size in sizes}
    hist = Counter(d for d in stack_distances(trace) if d is not None)
    ordered = sorted(hist.items())
    result = {}
    for size in sizes:
        hits = sum(n for d, n in ordered if d <= size)
        result[size] = hits / len(trace)
    return result


def simulated_hit_ratio(trace: Iterable[Hashable], factory: Callable[[], object]) -> float:
    """Replay ``trace`` through a fresh cache (cache-aside: get, put on miss)."""
    cache = factory()
    missing = object()
    hits = lookups = 0
    for key in trace:
        lookups += 1
        if cache.get(key, missing) is missing:  # type: ignore[attr-defined]
            cache.put(key, True)  # type: ignore[attr-defined]
        else:
            hits += 1
    return hits / lookups if lookups else 0.0


def size_for_target(curve: dict[int, float], target: float) -> int | None:
    """Smallest cache size that reaches ``target`` hit ratio, interpolating between points.

    Interpolation is linear in log(size), because for Zipf-like traffic each
    doubling of the cache adds a roughly constant number of points until the
    working set fits. Returns None when even the largest size falls short.
    """
    points = sorted(curve.items())
    if not points or points[-1][1] < target:
        return None
    if points[0][1] >= target:
        return points[0][0]
    for (s0, h0), (s1, h1) in zip(points, points[1:]):
        if h1 >= target:
            frac = (target - h0) / (h1 - h0) if h1 > h0 else 1.0
            return math.ceil(math.exp(math.log(s0) + frac * (math.log(s1) - math.log(s0))))
    return None  # unreachable, the last point reaches target


def gain_per_doubling(curve: dict[int, float]) -> list[float]:
    """Hit ratio added by each step of a curve whose sizes double (100, 200, 400, ...)."""
    points = sorted(curve.items())
    return [h1 - h0 for (_, h0), (_, h1) in zip(points, points[1:])]


# ---------------------------------------------------------------------------
# Memory per entry. The overheads are models, documented so they can be
# checked against the real thing (Redis MEMORY USAGE, memcached "stats slabs").
# ---------------------------------------------------------------------------

#: Redis 7 on 64-bit Linux keeps two hash tables (keys, and deadlines for keys
#: with a TTL). Each has one 8-byte slot per entry when full and two just
#: after it doubled, so 16 to 32 bytes per key; this is the middle.
REDIS_TABLE_SLOTS_BYTES = 24

#: memcached item header on 64-bit with CAS enabled.
MEMCACHED_ITEM_HEADER = 56


def jemalloc_bytes(size: int) -> int:
    """Bytes jemalloc hands out for a request of ``size``: the next size class.

    Classes are 16 bytes apart up to 128, then there are four per doubling
    (160, 192, 224, 256, 320, ... 1024, 1280, 1536, ...), so up to 20% of a
    larger allocation is padding.
    """
    if size <= 8:
        return 8
    step = 16 if size <= 128 else 1 << ((size - 1).bit_length() - 3)
    return step * math.ceil(size / step)


def _sds_bytes(length: int, smallest_header: int) -> int:
    """A Redis string: header (longer for longer strings), the bytes, a closing NUL."""
    header = 1 if length < 32 else 3 if length < 256 else 5 if length < 65536 else 9
    return max(header, smallest_header) + length + 1


def redis_entry_bytes(key_bytes: int, value_bytes: int) -> int:
    """Approximate bytes one Redis string entry with a TTL uses, allocation by allocation.

    Two dict entries of 24 bytes (one holds the deadline), the key string, and
    the value object of 16 bytes with its string, in one allocation when the
    value has at most 44 bytes. A real Redis 7.0 gives 1,413 bytes for a
    16-byte key and a 1 KB value, this model 1,416.
    """
    key = jemalloc_bytes(_sds_bytes(key_bytes, 1))
    if value_bytes <= 44:
        value = jemalloc_bytes(16 + _sds_bytes(value_bytes, 3))
    else:
        value = jemalloc_bytes(16) + jemalloc_bytes(_sds_bytes(value_bytes, 3))
    return 2 * jemalloc_bytes(24) + key + value + REDIS_TABLE_SLOTS_BYTES


def memcached_slab_classes(smallest: int = 96, growth: float = 1.25, page: int = 1024 * 1024) -> list[int]:
    """Chunk sizes of memcached's slab allocator (``-n``/``-f``), 8-byte aligned."""
    sizes, size = [], smallest
    while size <= page // 2:
        sizes.append(size)
        size = 8 * math.ceil(size * growth / 8)
    return sizes


def memcached_entry_bytes(key_bytes: int, value_bytes: int) -> int:
    """Chunk size an item occupies: header + key + value rounded up to its slab class.

    The gap between the item and its chunk is internal fragmentation, up to
    about 20% with the default growth factor of 1.25.
    """
    item = MEMCACHED_ITEM_HEADER + key_bytes + 1 + value_bytes + 2  # key NUL, value "\r\n"
    for chunk in memcached_slab_classes():
        if item <= chunk:
            return chunk
    return item  # large items are chained across pages; close enough here


def cache_memory_bytes(entries: int, per_entry: int, headroom: float = 0.25) -> int:
    """Memory to provision: entries x bytes per entry, plus headroom for fragmentation and growth."""
    return math.ceil(entries * per_entry * (1 + headroom))
