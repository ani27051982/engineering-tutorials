"""Unit tests: the booking flow (hold, pay, confirm, idempotency, cancel, modify, my bookings).

Author: Animesh Kumar Dubey
"""

import pytest

from hotel.booking import BadRequest, BookingConfig
from hotel.payments import FakePaymentGateway
from tests.helpers import body, service

pytestmark = pytest.mark.unit


def sellable(svc, night="2027-04-30"):
    r = svc.inventory.for_hotel("lis-007").night_row("lis-007", "std", night)
    return r["total_inventory"] + r["overbook_allowance"] - r["total_reserved"]


def test_reserve_pays_and_confirms_and_a_retry_with_the_key_replays():
    svc, _, pay, _ = service()
    first = svc.reserve(body(), "k1")
    assert (first.status, first.body["status"], first.body["charged_cents"]) == (201, "confirmed", 40_000)
    again = svc.reserve(body(), "k1")
    assert again.replayed and again.body == first.body
    assert sellable(svc) == 3 and pay.calls["charge"] == 1


def test_same_key_with_another_body_is_422_and_changes_nothing():
    svc, *_ = service()
    svc.reserve(body(), "k1")
    res = svc.reserve(body(rooms=2), "k1")
    assert res.status == 422 and res.body["error"] == "idempotency_key_reused"
    assert sellable(svc) == 3


def test_missing_key_and_bad_bodies_are_400():
    svc, *_ = service()
    with pytest.raises(BadRequest):
        svc.reserve(body(), None)
    for bad in (body(rooms=0), body(ci="2027-05-02", co="2027-05-01"), body(ci="2027-04-01", co="2027-04-02"),
                {**body(), "channel": "fax"}, body(mode="cash")):
        with pytest.raises(BadRequest):
            svc.reserve(bad, "k")


def test_declined_card_releases_the_hold_and_is_stored_for_replay():
    svc, *_ = service()
    res = svc.reserve(body(card="tok_declined"), "k1")
    assert res.status == 402 and sellable(svc) == 4
    assert svc.reserve(body(card="tok_declined"), "k1").replayed


def test_sold_out_is_409_with_the_night():
    svc, *_ = service(rooms=1)
    svc.reserve(body("ana"), "k1")
    res = svc.reserve(body("bob"), "k2")
    assert res.status == 409 and res.body == {"error": "sold_out", "night": "2027-04-30", "hotel_id": "lis-007",
                                              "room_type": "std"}


def test_payment_outage_compensates_and_the_key_can_be_retried():
    pay = FakePaymentGateway(down=True)
    svc, *_ = service(payments=pay)
    res = svc.reserve(body(), "k1")
    assert res.status == 503 and sellable(svc) == 4
    pay.down = False
    assert svc.reserve(body(), "k1").status == 201


def test_payment_timeout_is_retried_with_a_status_query_and_charged_once():
    svc, _, pay, _ = service()
    pay.fail_next(2, processed=False)
    res = svc.reserve(body(), "k1")
    assert res.status == 201 and pay.double_charges() == 0
    assert pay.net_for(res.body["reservation_id"]) == 40_000


def test_pay_at_hotel_guarantees_the_card_and_charges_nothing():
    svc, _, pay, _ = service()
    res = svc.reserve(body(mode="pay_at_hotel"), "k1")
    assert res.status == 201 and res.body["charged_cents"] == 0
    assert pay.lookup(f"{res.body['reservation_id']}:guarantee")["amount_cents"] == 0


def test_cancel_follows_the_policy_and_is_idempotent():
    svc, _, pay, box = service()
    rid = svc.reserve(body(), "k1").body["reservation_id"]
    box["d"] = "2027-04-27"  # 3 days before the 04-30 check-in: still free
    first = svc.cancel(rid)
    assert (first.body["rule"], first.body["refund_cents"]) == ("free", 40_000)
    assert svc.cancel(rid).replayed and pay.net_for(rid) == 0
    rid2 = svc.reserve(body("bob"), "k2").body["reservation_id"]
    box["d"] = "2027-04-28"
    late = svc.cancel(rid2)
    assert (late.body["rule"], late.body["fee_cents"], late.body["refund_cents"]) == ("one_night", 20_000, 20_000)


def test_late_cancel_of_pay_at_hotel_charges_one_night_on_the_guaranteed_card():
    svc, _, pay, box = service()
    rid = svc.reserve(body(mode="pay_at_hotel"), "k1").body["reservation_id"]
    box["d"] = "2027-04-29"  # 1 day before
    res = svc.cancel(rid)
    assert (res.body["rule"], res.body["fee_cents"]) == ("one_night", 20_000)
    assert pay.net_for(rid) == 20_000


def test_modify_charges_the_difference_and_a_full_night_keeps_the_old_booking():
    svc, *_ = service(rooms=1)
    rid = svc.reserve(body(ci="2027-05-02", co="2027-05-03"), "k1").body["reservation_id"]
    svc.reserve(body("bob", ci="2027-05-04", co="2027-05-05"), "k2")
    blocked = svc.modify(rid, "2027-05-03", "2027-05-05")
    assert blocked.status == 409 and svc.get(rid).body["check_in"] == "2027-05-02"
    res = svc.modify(rid, "2027-05-02", "2027-05-04")
    assert res.status == 200 and res.body["charged_cents"] == 32_000
    assert svc.audit()["drift"] == 0


def test_my_bookings_read_your_writes_falls_back_to_the_primary_until_the_replica_catches_up():
    svc, clock, *_ = service()
    svc.reserve(body(), "k1")
    assert len(svc.my_bookings("ana", "replica")["reservations"]) == 0
    fresh = svc.my_bookings("ana", "read_your_writes")
    assert fresh["source"] == "primary" and len(fresh["reservations"]) == 1
    clock.advance(1.0)
    later = svc.my_bookings("ana", "read_your_writes")
    assert later["source"] == "replica" and len(later["reservations"]) == 1


def test_holds_expire_and_a_late_confirm_is_409():
    svc, clock, *_ = service(config=BookingConfig(hold_ttl_s=60))
    rid = svc.create_hold(body(), "h1").body["reservation_id"]
    assert sellable(svc) == 3
    clock.advance(61)
    assert svc.expire_holds() == 1 and sellable(svc) == 4
    assert svc.confirm_hold(rid, {"mode": "pay_now", "card": "tok_visa"}).status == 409


def test_hold_then_confirm_pays_once_even_when_confirm_is_retried():
    svc, _, pay, _ = service()
    rid = svc.create_hold(body(), "h1").body["reservation_id"]
    assert svc.confirm_hold(rid, {"mode": "pay_now", "card": "tok_visa"}).status == 200
    assert svc.confirm_hold(rid, {"mode": "pay_now", "card": "tok_visa"}).replayed
    assert pay.net_for(rid) == 40_000


def test_search_cache_lags_and_the_db_search_does_not():
    svc, clock, *_ = service(rooms=1, lag_s=2.0)
    svc.reserve(body(), "k1")
    assert svc.search("lisbon", "2027-04-30", "2027-05-01")["results"]  # still shows the room
    assert svc.search("lisbon", "2027-04-30", "2027-05-01", source="db")["results"] == []
    clock.advance(2.0)
    svc.pump()
    assert svc.search("lisbon", "2027-04-30", "2027-05-01")["results"] == []


def test_refund_that_times_out_is_queued_and_retried_later():
    svc, _, pay, _ = service()
    rid = svc.reserve(body(), "k1").body["reservation_id"]
    pay.down = True
    assert svc.cancel(rid).status == 200
    assert len(svc.pending_money) == 1 and pay.net_for(rid) == 40_000
    pay.down = False
    assert svc.retry_pending() == 0 and pay.net_for(rid) == 0


def test_replica_keeps_the_newest_version_when_two_requests_log_out_of_order():
    svc, *_ = service()
    rid = svc.reserve(body(), "k1").body["reservation_id"]
    old = svc.inventory.for_reservation(rid).reservation(rid)
    svc.cancel(rid)
    svc.replica.record(old, now=0.0)  # a slower request writes its older copy last
    svc.replica.catch_up(now=1.0)
    assert svc.replica.rows[rid]["status"] == "cancelled"


def test_a_hold_that_expires_in_the_confirm_call_reaches_the_replica():
    svc, clock, pay, _ = service(config=BookingConfig(hold_ttl_s=60))
    card = {"mode": "pay_now", "card": "tok_visa"}
    early, late = (svc.create_hold(body(g), "h").body["reservation_id"] for g in ("ana", "bob"))
    clock.advance(59)
    pay.fail_next(1, processed=False)
    svc.sleep = lambda s: clock.advance(2)  # bob's hold runs out while his payment is retried
    assert svc.confirm_hold(late, card).body == {"error": "hold_expired"}
    assert svc.confirm_hold(early, card).body == {"error": "hold_expired"}  # found expired before paying
    assert svc.expire_holds() == 0 and svc.m.expired.total() == 2 and pay.net_for(late) == 0
    for guest in ("ana", "bob"):
        assert svc.my_bookings(guest)["reservations"][0]["status"] == "expired"  # the guest's own write
    clock.advance(1)
    svc.pump()
    assert svc.my_bookings("ana")["source"] == "replica" and svc.session_lsn == {}
    assert svc.my_bookings("ana")["reservations"][0]["status"] == "expired"


def test_hotels_that_do_not_exist_leave_nothing_in_memory():
    svc, *_ = service()
    for i in range(300):
        assert svc.reserve({**body(f"g{i}"), "hotel_id": f"nope-{i}"}, "k").status == 404
    assert sum(len(s._city) for s in svc.inventory.stores) == 1 and svc.idem.count() == {}


def test_moving_a_stay_to_nights_that_are_not_on_sale_is_404_and_changes_nothing():
    svc, _, pay, _ = service()
    rid = svc.reserve(body(), "k1").body["reservation_id"]
    res = svc.modify(rid, "2027-06-01", "2027-06-02")
    assert (res.status, res.body["error"]) == (404, "not_found")
    assert svc.get(rid).body["check_in"] == "2027-04-30" and pay.net_for(rid) == 40_000


def test_a_queued_movement_the_bank_declines_stays_queued_and_does_not_block_the_others():
    svc, _, pay, _ = service()
    first, second = (svc.reserve(body(g), "k").body["reservation_id"] for g in ("ana", "bob"))
    pay.down = True
    svc.cancel(first)
    svc.cancel(second)
    pay.down = False
    real = pay.refund
    pay.refund = lambda key, ref, cents: pay.charge_guaranteed(key, ref, "no such card", cents) if ref == first \
        else real(key, ref, cents)
    assert svc.retry_pending() == 1
    assert (pay.net_for(first), pay.net_for(second)) == (40_000, 0)
