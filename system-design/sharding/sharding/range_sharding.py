"""Example 1: range sharding.

Keys are kept in sorted order and each shard owns one contiguous range, as in
HBase regions, Bigtable tablets, MongoDB ranged shard keys or CockroachDB.

Why pick it: range scans ("all orders from March", "users a* to c*") touch
one or a few shards instead of all of them, and splitting a hot range is a
local operation.

The danger: monotonically increasing keys (timestamps, auto-increment ids) all
land in the last range, so one shard takes every write ("hot tail"). Hash
sharding avoids that at the cost of losing range scans.

Representation: a sorted list of split points ``splits`` and one more shard
than splits. Shard ``i`` owns ``splits[i-1] <= key < splits[i]``: each range
includes its lower bound and excludes its upper bound.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import bisect
from collections.abc import Sequence
from typing import Any


class RangeRouter:
    """Route a key to the shard whose half-open range ``[low, high)`` contains it.

    Keys must be mutually comparable (all ``str`` or all ``int``), because the
    ranges are defined by ordering.
    """

    def __init__(self, splits: Sequence[Any], shards: Sequence[str]) -> None:
        """Create a router.

        Args:
            splits: strictly increasing split points, e.g. ``["g", "n", "t"]``.
            shards: ``len(splits) + 1`` shard names, lowest range first.
        """
        if len(shards) != len(splits) + 1:
            raise ValueError("need exactly one more shard than split points")
        if any(a >= b for a, b in zip(splits, splits[1:])):
            raise ValueError("split points must be strictly increasing")
        if len(set(shards)) != len(shards):
            raise ValueError("shard names must be unique")
        self._splits = list(splits)
        self._shards = list(shards)

    def shard_for(self, key: Any) -> str:
        """Owner of ``key``.

        ``bisect_right`` puts a key equal to a split point into the upper
        range, matching the ``[low, high)`` convention. ``bisect_left`` would
        put it in the lower one, and keys exactly on a boundary would then be
        looked up on a different shard than the one a scan expects; see
        test_range_boundary_key_belongs_to_upper_shard.
        """
        return self._shards[bisect.bisect_right(self._splits, key)]

    def shards_for_range(self, low: Any, high: Any) -> list[str]:
        """Shards a scan over ``[low, high)`` must visit, in key order."""
        if high <= low:
            return []
        first = bisect.bisect_right(self._splits, low)
        # The last key of [low, high) is just below high, so high itself on a
        # boundary does not pull in the next shard.
        last = bisect.bisect_left(self._splits, high)
        return self._shards[first : last + 1]

    @property
    def shard_names(self) -> list[str]:
        """Shards in key order."""
        return list(self._shards)

    def ranges(self) -> list[tuple[Any, Any, str]]:
        """``(low, high, shard)`` triples; ``None`` means unbounded."""
        bounds = [None, *self._splits, None]
        return [(bounds[i], bounds[i + 1], s) for i, s in enumerate(self._shards)]

    def split(self, shard: str, at: Any, new_shard: str) -> RangeRouter:
        """Return a new router where ``shard``'s range is split at ``at``.

        Keys ``>= at`` move to ``new_shard``; every other shard is untouched,
        which is why splitting a hot range is cheap compared with rehashing.
        """
        index = self._shards.index(shard)
        low, high, _ = self.ranges()[index]
        if (low is not None and at <= low) or (high is not None and at >= high):
            raise ValueError(f"{at!r} is not strictly inside the range of {shard}")
        splits = self._splits[:index] + [at] + self._splits[index:]
        shards = self._shards[: index + 1] + [new_shard] + self._shards[index + 1 :]
        return RangeRouter(splits, shards)
