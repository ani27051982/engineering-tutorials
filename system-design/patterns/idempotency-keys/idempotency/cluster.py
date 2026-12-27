"""Partitioning: keys live on the same shard as the data they protect.

Every row in this lesson (account, transfer, idempotency key) belongs to one
client, and a client's rows all live on one shard:

    client id -> CRC-32 -> one of 64 slots -> slot table -> shard

Placing the key with the account is what makes the local work of a request
(debit the account, insert the transfer, move the key's recovery point) a
*single local transaction*. If keys were sharded by their own hash instead,
the key row and the account row would sit on two databases and a crash
between the two commits could debit the account while the key still says
"nothing done yet"; the retry would then debit it again.
:mod:`idempotency.placement` measures that, and the two-phase fix.

**Rebalancing.** Adding a shard moves whole slots, and with them *every* row
of those clients, keys included (:meth:`Cluster.add_shard`). Moving the
accounts but leaving the keys behind (``move_keys=False``, kept only for
the regression test) means a retry after the move finds no key on the new
shard and runs the transfer a second time.

Requests keep running during the move, so a request may look its shard up
just before the slot leaves it. :meth:`Cluster.transaction` therefore checks
the slot table again *after* it got the shard's lock, and starts over if the
client has moved: a write never lands on a shard that no longer owns it.

**Hot clients.** Slots spread clients, not load: one client with 15% of the
traffic puts at least 15% of the requests on one shard however many shards
there are. The simulation (``partitioning`` table) shows that floor; the
fix is to split the hot client by account (key scope "client + account")
or give it a shard of its own.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import threading
import zlib
from collections.abc import Iterator
from contextlib import ExitStack, contextmanager
from typing import Any

from idempotency.storage import TABLES, Shard, Tx

SLOTS = 64


def slot_of(client_id: str, slots: int = SLOTS) -> int:
    """Stable slot of a client (CRC-32, the same in every process, unlike ``hash``)."""
    return zlib.crc32(client_id.encode("utf-8")) % slots


class Cluster:
    """Shards plus the slot table that routes a client to its shard."""

    def __init__(self, shards: int = 4, slots: int = SLOTS) -> None:
        """Create ``shards`` empty shards; slot ``i`` starts on shard ``i % shards``."""
        if shards < 1 or slots < shards:
            raise ValueError("need at least one shard and no more shards than slots")
        self.slots = slots
        self.shards = [Shard(i) for i in range(shards)]
        self.slot_owner = [i % shards for i in range(slots)]
        self._resizing = threading.Lock()  # one add_shard at a time

    def shard_for(self, client_id: str) -> Shard:
        """The shard that holds every row of ``client_id`` (now: a rebalance may change it at any time)."""
        return self.shards[self.slot_owner[slot_of(client_id, self.slots)]]

    @contextmanager
    def _owner(self, client_id: str) -> Iterator[Shard]:
        """The client's shard, locked. The owner is looked up again under the lock, because the
        client's slot may have moved while this request waited for it."""
        while True:
            shard = self.shard_for(client_id)
            with shard.lock:
                if self.shard_for(client_id) is shard:
                    yield shard
                    return

    @contextmanager
    def transaction(self, client_id: str) -> Iterator[Tx]:
        """An atomic transaction on whichever shard owns ``client_id`` when it runs."""
        with self._owner(client_id) as shard, shard.transaction() as tx:
            yield tx

    def get(self, client_id: str, table: str, ident: Any) -> Any:
        """A committed read of one of ``client_id``'s rows."""
        with self._owner(client_id) as shard:
            return shard.get(table, ident)

    def slots_of(self, shard_id: int) -> list[int]:
        """Slots owned by one shard."""
        return [s for s, owner in enumerate(self.slot_owner) if owner == shard_id]

    def add_shard(self, move_keys: bool = True) -> dict:
        """Add one shard and move whole slots to it, rows and keys together.

        The new shard takes slots from whichever shard owns the most (highest
        slot number first) until every shard owns ``slots // n`` or one more.
        Every shard is locked before the slot table changes and until the rows
        have moved, so no request sees a client half moved (production systems
        freeze one slot at a time instead and answer its requests with a
        retryable 503 during the copy).
        """
        with self._resizing, ExitStack() as stack:
            new = Shard(len(self.shards))
            for shard in [*self.shards, new]:
                stack.enter_context(shard.lock)
            return self._move_slots(new, move_keys)

    def _move_slots(self, new: Shard, move_keys: bool) -> dict:
        """The body of :meth:`add_shard`; the caller holds the lock of every shard, the new one too."""
        self.shards.append(new)
        target = self.slots // len(self.shards)
        moved_slots: list[int] = []
        while len(self.slots_of(new.shard_id)) < target:
            donor = max(range(len(self.shards) - 1), key=lambda s: (len(self.slots_of(s)), -s))
            slot = self.slots_of(donor)[-1]
            self.slot_owner[slot] = new.shard_id
            moved_slots.append(slot)
        moved = {t: 0 for t in TABLES}
        left_behind = 0
        wanted = set(moved_slots)
        for shard in self.shards[:-1]:
            for table in TABLES:
                rows = shard.tables[table]
                for ident in [i for i, row in rows.items() if slot_of(row.client_id, self.slots) in wanted]:
                    if table == "keys" and not move_keys:
                        left_behind += 1
                        continue
                    new.tables[table][ident] = rows.pop(ident)
                    if table == "keys" and ident in shard.in_progress:
                        shard.in_progress.pop(ident)
                        new.in_progress[ident] = None
                    moved[table] += 1
        return {"slots_moved": len(moved_slots), "moved_slots": sorted(moved_slots), "rows_moved": moved,
                "keys_left_behind": left_behind}

    def count(self, table: str) -> int:
        """Rows of ``table`` over every shard."""
        return sum(len(s.rows(table)) for s in self.shards)
