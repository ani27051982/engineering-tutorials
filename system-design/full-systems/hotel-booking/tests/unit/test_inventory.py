"""Unit tests: the sqlite3 inventory store (schema, CHECK constraint, multi-night writes, lifecycle).

Author: Animesh Kumar Dubey
"""

import sqlite3

import pytest

from hotel.inventory import HoldExpired, InventoryStore, SoldOut
from tests.helpers import reservation, room_type, store_with_hotel

pytestmark = pytest.mark.unit


def test_allowance_is_rooms_times_percentage_rounded_down():
    s = store_with_hotel(rooms=30, pct=5)
    row = s.night_row("lis-007", "std", "2027-04-30")
    assert (row["total_inventory"], row["overbook_allowance"], row["total_reserved"]) == (30, 1, 0)


def test_check_constraint_refuses_a_write_past_inventory_plus_allowance():
    s = store_with_hotel(rooms=2, pct=50)
    s.raw_increment("lis-007", "std", "2027-04-30", 3)
    with pytest.raises(sqlite3.IntegrityError, match="CHECK constraint failed"):
        s.raw_increment("lis-007", "std", "2027-04-30", 1)
    assert s.night_row("lis-007", "std", "2027-04-30")["total_reserved"] == 3


def test_atomic_multi_night_is_all_or_nothing():
    s = store_with_hotel(rooms=1)
    s.raw_increment("lis-007", "std", "2027-05-01")
    with pytest.raises(SoldOut) as err:
        s.reserve_nights_atomic("lis-007", "std", "2027-04-30", "2027-05-03")
    assert err.value.night == "2027-05-01"
    assert s.night_row("lis-007", "std", "2027-04-30")["total_reserved"] == 0
    assert s.reserve_nights_atomic("lis-007", "std", "2027-05-02", "2027-05-04") == [16_000, 16_000]


def test_one_by_one_leaves_earlier_nights_reserved_and_audit_sees_drift():
    s = store_with_hotel(rooms=1)
    s.hold(reservation("lis-007.R1", ci="2027-05-01", co="2027-05-02"))
    out = s.reserve_nights_one_by_one("lis-007", "std", "2027-04-30", "2027-05-03")
    assert out == {"reserved": ["2027-04-30"], "failed": "2027-05-01"}
    assert s.audit()["drift"] == 1


def test_hold_confirm_release_lifecycle_keeps_counters_and_rows_in_step():
    s = store_with_hotel(rooms=3)
    row, replayed = s.hold(reservation("lis-007.R1", rooms=2, expires=100.0))
    assert (row["status"], replayed, row["amount_cents"]) == ("held", False, 2 * (20_000 + 20_000))  # Fri and Sat cost 25% more
    assert s.night_row("lis-007", "std", "2027-04-30")["total_reserved"] == 2
    assert s.confirm("lis-007.R1", "pay_now", row["amount_cents"], now=50.0)["status"] == "confirmed"
    assert s.release("lis-007.R1", "cancelled")["status"] == "cancelled"
    assert s.release("lis-007.R1", "cancelled")["status"] == "cancelled"  # idempotent
    assert s.night_row("lis-007", "std", "2027-04-30")["total_reserved"] == 0
    assert s.audit()["drift"] == 0


def test_hold_with_the_same_guest_and_key_replays_the_first_row():
    s = store_with_hotel()
    first, _ = s.hold(reservation("lis-007.R1", key="k1"))
    again, replayed = s.hold(reservation("lis-007.R2", key="k1"))
    assert replayed and again["reservation_id"] == first["reservation_id"]
    assert s.night_row("lis-007", "std", "2027-04-30")["total_reserved"] == 1


def test_confirm_after_the_hold_expired_releases_the_rooms():
    s = store_with_hotel(rooms=1)
    s.hold(reservation("lis-007.R1", expires=10.0))
    with pytest.raises(HoldExpired):
        s.confirm("lis-007.R1", "pay_now", 0, now=11.0)
    assert s.reservation("lis-007.R1")["status"] == "expired"
    assert s.night_row("lis-007", "std", "2027-04-30")["total_reserved"] == 0


def test_modify_is_one_transaction_and_a_full_night_leaves_the_booking_untouched():
    s = store_with_hotel(rooms=1)
    s.hold(reservation("lis-007.R1"))
    s.confirm("lis-007.R1", "pay_now", 0, now=0.0)
    s.hold(reservation("lis-007.R2", guest="other", ci="2027-05-02", co="2027-05-03"))
    with pytest.raises(SoldOut):
        s.modify("lis-007.R1", "2027-05-01", "2027-05-03")
    row = s.reservation("lis-007.R1")
    assert (row["check_in"], row["check_out"], row["status"]) == ("2027-04-30", "2027-05-02", "confirmed")
    old, new = s.modify("lis-007.R1", "2027-05-01", "2027-05-02")
    assert (new["check_in"], new["check_out"]) == ("2027-05-01", "2027-05-02")
    assert s.night_row("lis-007", "std", "2027-04-30")["total_reserved"] == 0
    assert s.audit()["drift"] == 0


def test_query_plans_use_the_intended_keys_and_indexes():
    s = store_with_hotel()
    assert "PRIMARY KEY" in " ".join(s.explain(
        "UPDATE room_inventory SET total_reserved = total_reserved + 1 WHERE hotel_id = ? AND room_type = ? "
        "AND night = ?", ("lis-007", "std", "2027-04-30")))
    assert "reservations_by_guest" in " ".join(s.explain(
        "SELECT * FROM reservations WHERE guest_id = ? ORDER BY check_in", ("g",)))
    assert "reservations_expiring" in " ".join(s.explain(
        "SELECT reservation_id FROM reservations WHERE status = 'held' AND hold_expires_at < ?", (1.0,)))


def test_search_city_needs_every_night_and_counts_rows_scanned():
    s = store_with_hotel(rooms=2)
    s.add_hotel("lis-008", "lisbon", "Other", 3, [room_type(1)], "2027-04-29", 5)
    s.raw_increment("lis-008", "std", "2027-05-01")
    results, scanned = s.search_city("lisbon", "2027-04-30", "2027-05-02")
    assert [r["hotel_id"] for r in results] == ["lis-007"]
    assert scanned == 4


def test_every_committed_write_becomes_an_event_with_a_newer_version():
    s = store_with_hotel()
    s.hold(reservation("lis-007.R1"))
    events = s.drain_changes()
    assert {e["night"] for e in events} == {"2027-04-30", "2027-05-01"}
    assert all(e["sellable"] == 9 and e["version"] == 1 and e["city"] == "lisbon" for e in events)
    assert s.drain_changes() == []


def test_export_import_moves_a_hotel_with_its_reservations():
    a, b = store_with_hotel(), InventoryStore()
    a.hold(reservation("lis-007.R1"))
    rows = b.import_hotel(a.export_hotel("lis-007"))
    a.delete_hotel("lis-007")
    assert rows > 0 and b.reservation("lis-007.R1")["status"] == "held"
    assert b.audit()["drift"] == 0 and a.hotel_ids() == []


def test_set_overbooking_changes_every_night_or_none():
    s = store_with_hotel(rooms=10)
    assert s.set_overbooking("lis-007", "std", 20) == 5  # five nights loaded
    s.raw_increment("lis-007", "std", "2027-05-01", 12)
    with pytest.raises(sqlite3.IntegrityError):
        s.set_overbooking("lis-007", "std", 10)  # 11 rooms at most, but 12 are sold on Saturday
    assert {s.night_row("lis-007", "std", n)["overbook_allowance"] for n in ("2027-04-30", "2027-05-01")} == {2}
