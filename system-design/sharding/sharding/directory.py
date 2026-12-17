"""Example 4: directory-based sharding.

A lookup table records which shard owns each partition (here: a tenant).
Nothing is computed from the key, so any placement is possible: put a whale
tenant on its own shard, keep a customer's data in their region, move one
tenant without touching anybody else. Vitess (vindexes), many multi-tenant
SaaS databases and HDFS's NameNode all keep such a directory.

The price: the directory is on every request path, so it must be fast,
cached and highly available, or it becomes the bottleneck and single point of
failure. Moving a partition also needs care: copy, switch the entry, then
delete (see :mod:`sharding.rebalancing`).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections import Counter
from collections.abc import Callable, Sequence


def tenant_of(key: object) -> str:
    """Default partition function: ``"acme:order-7"`` -> ``"acme"``.

    Keys without a colon are their own partition.
    """
    text = str(key)
    return text.split(":", 1)[0]


class DirectoryRouter:
    """Route keys by looking their partition up in an explicit table.

    Unknown partitions are placed on the shard with the fewest partitions (ties
    broken by shard order) and remembered, so placement is decided once.
    """

    def __init__(
        self,
        shards: Sequence[str],
        partition_of: Callable[[object], str] = tenant_of,
    ) -> None:
        """Create an empty directory over ``shards``."""
        if not shards:
            raise ValueError("need at least one shard")
        self._shards = list(shards)
        self._partition_of = partition_of
        self._table: dict[str, str] = {}

    def assign(self, partition: str, shard: str) -> None:
        """Pin ``partition`` to ``shard`` (initial placement or a planned move)."""
        if shard not in self._shards:
            raise KeyError(shard)
        self._table[partition] = shard

    def lookup(self, partition: str) -> str | None:
        """Current shard of ``partition`` without placing it."""
        return self._table.get(partition)

    def shard_for(self, key: object) -> str:
        """Owner of ``key``; places its partition on first sight."""
        partition = self._partition_of(key)
        shard = self._table.get(partition)
        if shard is None:
            load = Counter(self._table.values())
            shard = min(self._shards, key=lambda s: (load[s], self._shards.index(s)))
            self._table[partition] = shard
        return shard

    def add_shard(self, shard: str) -> None:
        """Make a new, empty shard available for future placements."""
        if shard in self._shards:
            raise ValueError(f"shard {shard!r} already exists")
        self._shards.append(shard)

    @property
    def shard_names(self) -> list[str]:
        """Shards in the order they were added."""
        return list(self._shards)

    def table(self) -> dict[str, str]:
        """Copy of the partition -> shard table."""
        return dict(self._table)

    def copy(self) -> DirectoryRouter:
        """An independent directory with the same shards and table."""
        clone = DirectoryRouter(self._shards, self._partition_of)
        clone._table = dict(self._table)
        return clone
