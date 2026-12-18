"""Small worlds shared by the unit and regression tests.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from hotel.booking import BookingConfig, BookingService
from hotel.clock import FakeClock
from hotel.inventory import InventoryStore
from hotel.payments import FakePaymentGateway
from hotel.search import AvailabilityCache, EventBus
from hotel.sharding import ShardedInventory

FIRST = "2027-04-29"
TODAY = "2027-04-20"


def room_type(rooms: int = 10, pct: int = 0, rt: str = "std", rate: int = 16_000) -> dict:
    return {"room_type": rt, "name": rt, "max_guests": 2, "rooms": rooms, "base_rate_cents": rate,
            "overbook_pct": pct}


def store_with_hotel(rooms: int = 10, pct: int = 0, hotel_id: str = "lis-007", n: int = 5) -> InventoryStore:
    s = InventoryStore()
    s.add_hotel(hotel_id, "lisbon", "Hotel", 4, [room_type(rooms, pct)], FIRST, n)
    s.drain_changes()
    return s


def reservation(rid: str, guest: str = "g", ci: str = "2027-04-30", co: str = "2027-05-02", rooms: int = 1,
                hotel_id: str = "lis-007", key: str | None = None, expires: float | None = None) -> dict:
    return {"reservation_id": rid, "guest_id": guest, "hotel_id": hotel_id, "room_type": "std", "check_in": ci,
            "check_out": co, "rooms": rooms, "hold_expires_at": expires, "created_at": 0.0, "idem_key": key}


def body(guest: str = "ana", ci: str = "2027-04-30", co: str = "2027-05-02", rooms: int = 1, mode: str = "pay_now",
         card: str = "tok_visa", hotel_id: str = "lis-007") -> dict:
    return {"guest_id": guest, "hotel_id": hotel_id, "room_type": "std", "check_in": ci, "check_out": co,
            "rooms": rooms, "payment": {"mode": mode, "card": card}}


def service(rooms: int = 4, pct: int = 0, lag_s: float = 1.0, today: str = TODAY, payments=None,
            config: BookingConfig | None = None, versioned: bool = True, n: int = 7):
    """A one-hotel BookingService on a fake clock: returns (svc, clock, payments, today_box)."""
    clock = FakeClock(0.0)
    inv = ShardedInventory(4)
    inv.for_hotel("lis-007").add_hotel("lis-007", "lisbon", "Hotel", 4, [room_type(rooms, pct)], FIRST, n)
    inv.drain_changes()
    cache = AvailabilityCache(versioned=versioned)
    cache.load(inv.stores)
    pay = payments or FakePaymentGateway(seed=3)
    box = {"d": today}
    svc = BookingService(inv, clock, payments=pay, cache=cache, bus=EventBus(lag_s=lag_s), today=lambda: box["d"],
                         config=config or BookingConfig())
    return svc, clock, pay, box
