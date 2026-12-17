"""Example 2: hash mod N.

``shard = hash(key) % N``. Even spread, no lookup table, one line of code.

The catch is resharding: change N and almost every key changes shard. Going
from N to N+1 shards keeps a key in place only when ``h % N == h % (N+1)``,
which happens for about 1/(N+1) of keys, so about N/(N+1) of all data moves
(80% for 4 -> 5). Example 3 (consistent hashing) exists to fix exactly this.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Sequence

from sharding.hashing import stable_hash


class ModuloRouter:
    """Route ``key`` to ``shards[stable_hash(key) % len(shards)]``."""

    def __init__(self, shards: Sequence[str]) -> None:
        """Create a router over ``shards``. Order matters: it defines the index."""
        if not shards:
            raise ValueError("need at least one shard")
        if len(set(shards)) != len(shards):
            raise ValueError("shard names must be unique")
        self._shards = list(shards)

    def shard_for(self, key: object) -> str:
        """Owner of ``key``."""
        return self._shards[stable_hash(key) % len(self._shards)]

    @property
    def shard_names(self) -> list[str]:
        """Shards in index order."""
        return list(self._shards)

    def with_shards(self, shards: Sequence[str]) -> ModuloRouter:
        """A new router over a different shard list (routers are immutable)."""
        return ModuloRouter(shards)
