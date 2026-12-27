"""One database shard with atomic transactions (all in memory).

A :class:`Shard` holds three tables (``accounts``, ``transfers``, ``keys``)
and a lock. :meth:`Shard.transaction` gives a :class:`Tx` that stages writes
and applies them all at commit, or none of them if the block raises. That is
the one property the idempotency design needs from its database: the key
row and the business rows it protects change *together* or not at all.

The shard also keeps an index of the keys that are still ``in_progress``, so
the recovery worker can find unfinished work without scanning every key (in
PostgreSQL this is a partial index ``WHERE status = 'in_progress'``).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import threading
from collections.abc import Iterator
from contextlib import contextmanager
from typing import Any

from idempotency.model import IN_PROGRESS

TABLES = ("accounts", "transfers", "keys")

_DELETED = object()


class Tx:
    """Staged writes on one shard; nothing is visible to others until commit."""

    def __init__(self, shard: Shard) -> None:
        """Start an empty transaction on ``shard`` (the caller holds its lock)."""
        self._shard = shard
        self._writes: dict[tuple[str, Any], Any] = {}

    def get(self, table: str, ident: Any) -> Any:
        """Read a row, seeing this transaction's own writes first."""
        staged = self._writes.get((table, ident))
        if staged is _DELETED:
            return None
        if staged is not None:
            return staged
        return self._shard.tables[table].get(ident)

    def put(self, table: str, ident: Any, row: Any) -> None:
        """Stage an insert or update."""
        self._writes[(table, ident)] = row

    def delete(self, table: str, ident: Any) -> None:
        """Stage a delete."""
        self._writes[(table, ident)] = _DELETED

    def commit(self) -> None:
        """Apply every staged write (called by :meth:`Shard.transaction`)."""
        for (table, ident), row in self._writes.items():
            rows = self._shard.tables[table]
            if row is _DELETED:
                rows.pop(ident, None)
                if table == "keys":
                    self._shard.in_progress.pop(ident, None)
                continue
            rows[ident] = row
            if table == "keys":
                if getattr(row, "status", None) == IN_PROGRESS:
                    self._shard.in_progress[ident] = None
                else:
                    self._shard.in_progress.pop(ident, None)
        self._shard.commits += 1


class Shard:
    """One database: three tables, one lock, atomic transactions."""

    def __init__(self, shard_id: int) -> None:
        """Create an empty shard."""
        self.shard_id = shard_id
        self.tables: dict[str, dict[Any, Any]] = {t: {} for t in TABLES}
        self.in_progress: dict[Any, None] = {}  # ordered set of key idents
        self.lock = threading.RLock()
        self.commits = 0

    @contextmanager
    def transaction(self) -> Iterator[Tx]:
        """``with shard.transaction() as tx:`` commits on exit, discards on an exception."""
        with self.lock:
            tx = Tx(self)
            yield tx
            tx.commit()

    def get(self, table: str, ident: Any) -> Any:
        """A committed read outside any transaction."""
        with self.lock:
            return self.tables[table].get(ident)

    def rows(self, table: str) -> list[Any]:
        """A snapshot of every committed row of ``table``."""
        with self.lock:
            return list(self.tables[table].values())

    def in_progress_keys(self) -> list[Any]:
        """Idents of keys still in progress, oldest insert first."""
        with self.lock:
            return list(self.in_progress)

    def stale_keys(self, now: float) -> list[tuple[float, Any]]:
        """``(updated_at, ident)`` of every in-progress key whose lease has expired."""
        with self.lock:
            rows = [self.tables["keys"][ident] for ident in self.in_progress]
        return [(row.updated_at, row.ident) for row in rows if row.locked_until <= now]
