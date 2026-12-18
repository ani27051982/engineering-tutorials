"""Shard inventory and reservations by hotel id; rebalance; pin hot hotels.

Everything a booking touches belongs to one hotel: its inventory rows for
the nights of the stay and the reservation row. So the shard key is the
**hotel id**, and a hold, a confirmation, a cancellation or a modification
is always a transaction on one shard, never a distributed one.

Routing has two levels, as in many sharded databases:

1. ``crc32(hotel_id) % 64`` gives a **slot**; a slot table maps each slot to
   a shard. Adding a shard moves whole slots (and only the hotels in them),
   not a rehash of everything.
2. A **directory of overrides** pins one hotel to one shard, whatever its
   slot says. That is the tool for a hot hotel: the three hotels next to the
   stadium during a final can each get a shard of their own.

The search index is *not* sharded this way: a city search would have to ask
every shard (scatter-gather). It lives in :mod:`hotel.search`, partitioned
by city and night, and is fed by the inventory change events.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import zlib
from collections import Counter as Tally

from hotel.inventory import InventoryStore

SLOTS = 64


def slot_of(hotel_id: str) -> int:
    """The hotel's slot: CRC-32 of its id modulo 64 (stable across processes and versions)."""
    return zlib.crc32(hotel_id.encode()) % SLOTS


def reservation_hotel(reservation_id: str) -> str:
    """Reservation ids embed the hotel id (``<hotel_id>.R<n>``), so a lookup by id needs no directory."""
    hotel_id, sep, _ = reservation_id.rpartition(".")
    if not sep or not hotel_id:
        raise KeyError(reservation_id)
    return hotel_id


class ShardedInventory:
    """N :class:`InventoryStore` shards behind a slot table and a pin directory."""

    def __init__(self, shards: int = 4, path_fn=None) -> None:
        """Create ``shards`` stores (in memory unless ``path_fn(i)`` gives a file path)."""
        if shards < 1:
            raise ValueError("need at least one shard")
        self._path_fn = path_fn or (lambda i: ":memory:")
        self.stores = [InventoryStore(self._path_fn(i), f"shard-{i}") for i in range(shards)]
        self.slot_table = [s % shards for s in range(SLOTS)]
        self.pins: dict[str, int] = {}
        self.moves: list[dict] = []

    # -- routing ---------------------------------------------------------------
    def shard_index(self, hotel_id: str) -> int:
        """Which shard holds this hotel: a pin if there is one, else its slot's shard."""
        pinned = self.pins.get(hotel_id)
        return pinned if pinned is not None else self.slot_table[slot_of(hotel_id)]

    def for_hotel(self, hotel_id: str) -> InventoryStore:
        """The store of the shard that owns ``hotel_id``."""
        return self.stores[self.shard_index(hotel_id)]

    def for_reservation(self, reservation_id: str) -> InventoryStore:
        """The store that holds a reservation (from the hotel id inside its id)."""
        return self.for_hotel(reservation_hotel(reservation_id))

    def hotels_per_shard(self) -> list[int]:
        """How many hotels each shard holds."""
        return [len(s.hotel_ids()) for s in self.stores]

    # -- rebalancing -------------------------------------------------------------
    def add_shard(self) -> dict:
        """Add one shard and move whole slots to it until every shard has about the same number.

        Returns what moved: slots, hotels and rows. Pinned hotels stay where
        their pin says. Each hotel is copied, then deleted from its old shard
        (in a real system: copy, catch up from the change log, switch the
        route, then delete; here the process is stopped while it moves).
        """
        new = len(self.stores)
        self.stores.append(InventoryStore(self._path_fn(new), f"shard-{new}"))
        target = SLOTS // len(self.stores)
        owned = Tally(self.slot_table)
        moved_slots: list[int] = []
        for slot in range(SLOTS):
            src = self.slot_table[slot]
            if len(moved_slots) >= target:
                break
            if owned[src] > target:
                self.slot_table[slot] = new
                owned[src] -= 1
                owned[new] += 1
                moved_slots.append(slot)
        moved_hotels, rows = 0, 0
        for i, store in enumerate(self.stores[:new]):
            for hotel_id in store.hotel_ids():
                if hotel_id in self.pins or slot_of(hotel_id) not in moved_slots:
                    continue
                rows += self._move(hotel_id, store, self.stores[new])
                moved_hotels += 1
        out = {"shards": len(self.stores), "slots_moved": len(moved_slots), "hotels_moved": moved_hotels,
               "rows_moved": rows}
        self.moves.append({"op": "add_shard", **out})
        return out

    def pin(self, hotel_id: str, shard: int | None = None) -> dict:
        """Pin a (hot) hotel to ``shard``; with no shard given, to a new, empty one."""
        if shard is None:
            shard = len(self.stores)
            self.stores.append(InventoryStore(self._path_fn(shard), f"shard-{shard}"))
        src = self.for_hotel(hotel_id)
        dst = self.stores[shard]
        rows = 0 if src is dst else self._move(hotel_id, src, dst)
        self.pins[hotel_id] = shard
        out = {"hotel_id": hotel_id, "shard": shard, "rows_moved": rows}
        self.moves.append({"op": "pin", **out})
        return out

    @staticmethod
    def _move(hotel_id: str, src: InventoryStore, dst: InventoryStore) -> int:
        rows = src.export_hotel(hotel_id)
        n = dst.import_hotel(rows)
        src.delete_hotel(hotel_id)
        return n

    # -- whole-system helpers ------------------------------------------------------
    def search_city(self, city: str, check_in: str, check_out: str, rooms: int = 1) -> tuple[list[dict], list[int]]:
        """Scatter-gather search over every shard: (merged results, rows scanned per shard)."""
        results: list[dict] = []
        scanned: list[int] = []
        for store in self.stores:
            found, n = store.search_city(city, check_in, check_out, rooms)
            results += found
            scanned.append(n)
        results.sort(key=lambda r: (r["total_cents"], r["hotel_id"], r["room_type"]))
        return results, scanned

    def drain_changes(self) -> list[dict]:
        """Committed inventory changes of every shard."""
        out: list[dict] = []
        for store in self.stores:
            out += store.drain_changes()
        return out

    def audit(self) -> dict:
        """The inventory invariants summed over every shard."""
        parts = [s.audit() for s in self.stores]
        keys = ("nights", "reserved_room_nights", "over_allowance", "drift", "sold_beyond_allowance",
                "active_reservations")
        return {k: sum(p[k] for p in parts) for k in keys}

    def reservations_for_guest(self, guest_id: str) -> list[dict]:
        """A guest's reservations from every shard (primary reads)."""
        rows: list[dict] = []
        for store in self.stores:
            rows += store.reservations_for_guest(guest_id)
        rows.sort(key=lambda r: (r["check_in"], r["reservation_id"]))
        return rows

    def counts_by_status(self) -> dict[str, int]:
        """Reservations by status over every shard."""
        total: Tally = Tally()
        for s in self.stores:
            total.update(s.counts_by_status())
        return dict(total)

    def statements(self) -> list[int]:
        """SQL statements executed per shard so far."""
        return [s.statements for s in self.stores]
