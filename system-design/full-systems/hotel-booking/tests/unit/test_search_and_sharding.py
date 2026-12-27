"""Unit tests: the event bus, the availability cache and the sharded inventory.

Author: Animesh Kumar Dubey
"""

import pytest

from hotel.search import AvailabilityCache, EventBus, stale_entries
from hotel.sharding import SLOTS, ShardedInventory, reservation_hotel, slot_of
from tests.helpers import reservation, room_type

pytestmark = pytest.mark.unit


def ev(version, sellable, night="2027-04-30"):
    return {"city": "lisbon", "hotel_id": "h", "room_type": "std", "night": night, "sellable": sellable,
            "rate_cents": 100, "version": version}


def test_event_bus_delivers_after_the_lag_and_reports_its_age():
    bus = EventBus(lag_s=2.0)
    bus.publish([ev(1, 5)], now=10.0)
    assert bus.due(11.9) == [] and bus.oldest_pending_age(11.0) == 1.0
    assert len(bus.due(12.0)) == 1 and len(bus) == 0


def test_versioned_cache_ignores_an_older_event_and_last_write_wins_does_not():
    good, bad = AvailabilityCache(True), AvailabilityCache(False)
    for c in (good, bad):
        c.apply(ev(2, 0))
        c.apply(ev(1, 1))
    assert good.entry("lisbon", "2027-04-30", "h", "std")[0] == 0
    assert bad.entry("lisbon", "2027-04-30", "h", "std")[0] == 1


def test_cache_search_needs_every_night_and_takes_the_minimum():
    c = AvailabilityCache()
    c.apply(ev(1, 3))
    c.apply(ev(1, 1, night="2027-05-01"))
    results, touched = c.search("lisbon", "2027-04-30", "2027-05-02")
    assert results == [{"hotel_id": "h", "room_type": "std", "available": 1, "total_cents": 200}] and touched == 2
    assert c.search("lisbon", "2027-04-30", "2027-05-02", rooms=2)[0] == []
    assert c.search("lisbon", "2027-04-30", "2027-05-03")[0] == []  # no entry for 05-02


def test_routing_is_stable_and_reservation_ids_carry_the_hotel():
    inv = ShardedInventory(4)
    assert 0 <= slot_of("lis-007") < SLOTS
    assert inv.shard_index("lis-007") == ShardedInventory(4).shard_index("lis-007")
    assert reservation_hotel("lis-007.R0000001") == "lis-007"


def _world(inv, n=40):
    for i in range(n):
        h = f"lis-{i:03d}"
        inv.for_hotel(h).add_hotel(h, "lisbon", h, 3, [room_type(5)], "2027-04-29", 3)
    inv.drain_changes()


def test_adding_a_shard_moves_only_some_slots_and_keeps_every_row():
    inv = ShardedInventory(4)
    _world(inv)
    inv.for_hotel("lis-001").hold(reservation("lis-001.R1", hotel_id="lis-001"))
    before = inv.audit()["nights"]
    moved = inv.add_shard()
    assert 0 < moved["slots_moved"] < SLOTS // 2
    assert inv.audit()["nights"] == before and sum(inv.hotels_per_shard()) == 40
    assert inv.for_reservation("lis-001.R1").reservation("lis-001.R1")["status"] == "held"


def test_pinning_a_hot_hotel_moves_it_to_its_own_shard():
    inv = ShardedInventory(4)
    _world(inv)
    old = inv.for_hotel("lis-003")
    out = inv.pin("lis-003")  # no shard given: a new, empty one
    assert (out["shard"], out["rows_moved"]) == (4, 5)  # 1 hotel, 1 room type, 3 nights
    assert inv.shard_index("lis-003") == 4 and inv.hotels_per_shard()[4] == 1
    assert inv.for_hotel("lis-003").night_row("lis-003", "std", "2027-04-30") is not None
    assert old.night_row("lis-003", "std", "2027-04-30") is None
    target = (inv.shard_index("lis-004") + 1) % 4
    assert inv.pin("lis-004", target)["rows_moved"] == 5 and inv.shard_index("lis-004") == target


def test_scatter_gather_search_equals_a_single_shard_search():
    one, four = ShardedInventory(1), ShardedInventory(4)
    _world(one)
    _world(four)
    r1, rows1 = one.search_city("lisbon", "2027-04-29", "2027-05-01")
    r4, rows4 = four.search_city("lisbon", "2027-04-29", "2027-05-01")
    assert sorted(x["hotel_id"] for x in r1) == sorted(x["hotel_id"] for x in r4)
    assert sum(rows1) == sum(rows4) and len(rows4) == 4


def test_stale_entries_is_zero_once_every_event_is_applied():
    inv = ShardedInventory(2)
    _world(inv, 4)
    cache = AvailabilityCache()
    cache.load(inv.stores)
    inv.for_hotel("lis-001").hold(reservation("lis-001.R1", hotel_id="lis-001", ci="2027-04-29",
                                              co="2027-04-30"))
    assert stale_entries(cache, inv.stores) == 1
    for e in inv.drain_changes():
        cache.apply(e)
    assert stale_entries(cache, inv.stores) == 0
