"""Slot routing by account id: which shard holds an account and everything it owns.

Every row the store keeps is owned by one account: the account itself, its
ledger lines, the idempotency records scoped to it, its payouts and its
outbox events. So one routing key (the account id) places all of them, and
moving an account between shards moves all of them together.

``slot = CRC-32(account id) mod slots`` and a slot table maps each slot to a
shard. Adding a shard moves whole slots, never single rows, and only from
the fullest shards: with 64 slots going from 4 to 5 shards moves 12 slots
(19% of the data) instead of the 80% that ``hash mod shards`` would move.

The core never sees any of this. It asks a unit of work for an account; the
store adapter routes the read and the commit.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import zlib


def slot_of(account_id: str, slots: int) -> int:
    """The slot of an account: CRC-32 of its id modulo the number of slots (stable across processes)."""
    return zlib.crc32(account_id.encode()) % slots


class SlotRouter:
    """A slot table: ``owner[slot]`` is the shard index. ``epoch`` changes whenever it does."""

    def __init__(self, slots: int, shards: int) -> None:
        """Spread ``slots`` round-robin over ``shards``."""
        if slots < shards or shards < 1:
            raise ValueError("need at least one shard and at least one slot per shard")
        self.slots = slots
        self.owner = [s % shards for s in range(slots)]
        self.epoch = 0

    @property
    def shards(self) -> int:
        """Number of shards that own at least one slot (or were added)."""
        return max(self.owner) + 1

    def shard_of(self, account_id: str) -> int:
        """The shard index that holds ``account_id``."""
        return self.owner[slot_of(account_id, self.slots)]

    def slots_of(self, shard: int) -> list[int]:
        """Slots owned by one shard."""
        return [s for s, o in enumerate(self.owner) if o == shard]

    def plan_add_shard(self, new_shard: int) -> dict[int, int]:
        """Slots to give the new shard: taken from the fullest shards until it has its fair share.

        Returns ``{slot: old shard}``. Deterministic: ties go to the lowest shard
        index, and the highest slot of a shard moves first.
        """
        counts: dict[int, list[int]] = {}
        for slot, owner in enumerate(self.owner):
            counts.setdefault(owner, []).append(slot)
        target = self.slots // (new_shard + 1)
        moves: dict[int, int] = {}
        for _ in range(target):
            donor = max(sorted(counts), key=lambda s: len(counts[s]))
            slot = counts[donor].pop()
            moves[slot] = donor
        return moves

    def assign(self, slots: dict[int, int]) -> None:
        """Point each slot at its new shard and bump the epoch."""
        for slot, shard in slots.items():
            self.owner[slot] = shard
        self.epoch += 1
