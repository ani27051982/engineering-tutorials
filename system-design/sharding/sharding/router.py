"""The interface every sharding strategy implements.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Protocol


class ShardRouter(Protocol):
    """Maps a key to the name of the shard that owns it.

    Routers are pure: they hold no data, only the rule. That is what lets
    :class:`sharding.store.ShardedKeyValueStore` swap one router for another
    during a migration and ask both "where was this key?" and "where should it
    be now?".
    """

    def shard_for(self, key: object) -> str:
        """Name of the shard that owns ``key``."""
        ...

    @property
    def shard_names(self) -> list[str]:
        """Every shard this router can return, in a stable order."""
        ...
