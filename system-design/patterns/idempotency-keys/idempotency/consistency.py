"""Why the key store must be strongly consistent per key.

The claim step is a *compare-and-set*: "insert this key if it is absent" on
the key's primary, inside the same transaction as the lookup (that is what
:meth:`TransferService.begin` does under the shard's lock, and what
``INSERT ... ON CONFLICT DO NOTHING`` or a DynamoDB conditional put does).
Every request for one key is ordered on one leader: linearizable per key.

The tempting alternative is to look the key up on a read replica (cheaper,
closer) and insert on the primary only if the replica said "absent". The
replica lags the primary, so two duplicates a few milliseconds apart both
read "absent" and both run. :class:`LaggedKeyStore` reproduces that with a
replica that applies the primary's writes ``lag_ms`` late.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations


class LaggedKeyStore:
    """A primary and one asynchronous replica that sees each write ``lag_ms`` later."""

    def __init__(self, lag_ms: float) -> None:
        """Empty store; ``lag_ms`` is the replication delay."""
        self.lag_ms = lag_ms
        self.primary: dict[str, str] = {}
        self._log: list[tuple[float, str, str]] = []  # (visible_on_replica_at, key, value)

    def replica_get(self, key: str, now: float) -> str | None:
        """Read from the replica: only writes older than the lag are visible."""
        value = None
        for visible_at, k, v in self._log:
            if k == key and visible_at <= now:
                value = v
        return value

    def claim_check_then_insert_on_replica(self, key: str, owner: str, now: float) -> bool:
        """Read the replica, then blindly write the primary: two duplicates can both win."""
        if self.replica_get(key, now) is not None:
            return False
        self.primary[key] = owner
        self._log.append((now + self.lag_ms, key, owner))
        return True

    def claim_compare_and_set_on_primary(self, key: str, owner: str, now: float) -> bool:
        """Insert only if absent, on the primary, atomically: exactly one wins."""
        if key in self.primary:
            return False
        self.primary[key] = owner
        self._log.append((now + self.lag_ms, key, owner))
        return True


def duplicate_race(lag_ms: float = 50, gap_ms: float = 10) -> dict:
    """Two requests with one key, ``gap_ms`` apart: how many run under each claim."""
    out = {}
    for name in ("check_then_insert_on_replica", "compare_and_set_on_primary"):
        store = LaggedKeyStore(lag_ms)
        claim = getattr(store, "claim_" + name)
        winners = [claim("k1", "first", 0.0), claim("k1", "second", gap_ms)]
        out[name] = sum(winners)
    return {"lag_ms": lag_ms, "gap_ms": gap_ms, "requests_that_ran": out}
