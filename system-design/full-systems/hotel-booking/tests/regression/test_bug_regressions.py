"""Named bug regressions: each test is a bug this design had (or the lesson keeps on purpose) and its fix.

Author: Animesh Kumar Dubey
"""

import pytest

from hotel import channels, contention
from hotel.booking import BookingConfig
from hotel.inventory import SoldOut
from hotel.payments import FakePaymentGateway
from hotel.search import AvailabilityCache
from hotel.simulation import SimConfig, run
from tests.helpers import body, reservation, service, store_with_hotel

pytestmark = pytest.mark.regression

SHORT = dict(duration_s=20.0, ramp=(3.0, 5.0, 15.0, 17.0), event_window=(4.0, 16.0), peak_rate=120.0)


def test_bug_nights_reserved_one_by_one_leaked_rooms_on_a_partial_booking():
    bug, fix = store_with_hotel(rooms=1), store_with_hotel(rooms=1)
    for s in (bug, fix):
        s.hold(reservation("lis-007.R1", ci="2027-05-01", co="2027-05-02"))  # Saturday taken
    bug.reserve_nights_one_by_one("lis-007", "std", "2027-04-30", "2027-05-03")
    with pytest.raises(SoldOut):
        fix.reserve_nights_atomic("lis-007", "std", "2027-04-30", "2027-05-03")
    assert bug.audit()["drift"] == 1  # Friday is off sale with no reservation behind it
    assert fix.audit()["drift"] == 0 and fix.night_row("lis-007", "std", "2027-04-30")["total_reserved"] == 0


def test_bug_read_then_blind_write_lost_an_update_and_oversold_the_last_room():
    bug = contention.run("no lock", 2, 1, 0.0)
    assert (bug["booked"], bug["oversold"], bug["lost_updates"]) == (2, 1, 1)
    for strategy in ("optimistic", "conditional", "pessimistic"):
        fix = contention.run(strategy, 2, 1, 0.0)
        assert (fix["booked"], fix["oversold"]) == (1, 0)


def test_bug_reordered_inventory_events_left_the_cache_showing_rooms_that_were_gone():
    newer = {"city": "lisbon", "hotel_id": "h", "room_type": "std", "night": "2027-05-01", "sellable": 0,
             "rate_cents": 1, "version": 2}
    older = {**newer, "sellable": 1, "version": 1}
    bug, fix = AvailabilityCache(versioned=False), AvailabilityCache(versioned=True)
    for c in (bug, fix):
        c.apply(newer)
        c.apply(older)
    assert bug.entry("lisbon", "2027-05-01", "h", "std")[0] == 1
    assert fix.entry("lisbon", "2027-05-01", "h", "std")[0] == 0
    bug_run = run(SimConfig("bug", event_jitter_s=3.0, versioned_cache=False, **SHORT))
    fix_run = run(SimConfig("fix", event_jitter_s=3.0, **SHORT))
    assert bug_run["cache_stale_entries_after_settle"] > 0 == fix_run["cache_stale_entries_after_settle"]


def test_bug_modify_as_separate_cancel_and_book_lost_the_original_room():
    def one_room():
        s = store_with_hotel(rooms=1)
        s.hold(reservation("lis-007.R1", guest="mia", ci="2027-04-30", co="2027-05-02"))
        return s
    bug = one_room()
    bug.release("lis-007.R1", "cancelled")
    bug.hold(reservation("lis-007.R2", guest="max", ci="2027-05-01", co="2027-05-02"))  # in between
    with pytest.raises(SoldOut):
        bug.reserve_nights_atomic("lis-007", "std", "2027-05-01", "2027-05-03")
    assert bug.reservations_for_guest("mia")[0]["status"] == "cancelled"  # mia lost her room
    fix = one_room()
    fix.modify("lis-007.R1", "2027-05-01", "2027-05-03")
    with pytest.raises(SoldOut):
        fix.hold(reservation("lis-007.R2", guest="max", ci="2027-05-01", co="2027-05-02"))
    assert fix.reservation("lis-007.R1")["status"] == "held" and fix.audit()["drift"] == 0


def test_bug_retry_without_idempotency_key_double_booked():
    bug = run(SimConfig("bug", duplicate_rate=0.10, use_idempotency=False, **SHORT))
    fix = run(SimConfig("fix", duplicate_rate=0.10, **SHORT))
    assert bug["double_bookings"] > 0
    assert fix["double_bookings"] == 0 and fix["counts"]["replays"] > 0


def test_bug_blind_payment_retry_after_timeout_double_charged():
    bug_gw = FakePaymentGateway(idempotent=False)
    svc, *_ = service(payments=bug_gw, config=BookingConfig(status_query=False))
    bug_gw.fail_next(1, processed=True)
    rid = svc.reserve(body(), "k").body["reservation_id"]
    assert bug_gw.net_for(rid) == 80_000 and bug_gw.double_charges() == 1
    svc, _, fix_gw, _ = service()
    fix_gw.fail_next(1, processed=True)
    rid = svc.reserve(body(), "k").body["reservation_id"]
    assert fix_gw.net_for(rid) == 40_000 and fix_gw.double_charges() == 0


def test_bug_refund_timeout_after_cancel_crashed_the_request():
    svc, _, pay, _ = service()
    rid = svc.reserve(body(), "k").body["reservation_id"]
    pay.fail_next(4, processed=False)  # every attempt of the refund times out
    res = svc.cancel(rid)  # used to raise PaymentTimeout after the rooms were already released
    assert res.status == 200 and res.body["status"] == "cancelled"
    assert len(svc.pending_money) == 1
    assert svc.retry_pending() == 0 and pay.net_for(rid) == 0


def test_bug_retry_after_payment_outage_replayed_the_cancelled_hold():
    pay = FakePaymentGateway(down=True)
    svc, *_ = service(payments=pay)
    assert svc.reserve(body(), "k").status == 503
    pay.down = False
    res = svc.reserve(body(), "k")  # used to answer 409 reservation_cancelled
    assert res.status == 201 and res.body["status"] == "confirmed"
    assert svc.audit()["drift"] == 0


def test_bug_hold_never_expired_and_kept_the_room_off_sale():
    svc, clock, *_ = service(rooms=1, config=BookingConfig(hold_ttl_s=600))
    svc.create_hold(body("abandoned"), "h")
    assert svc.reserve(body("ben"), "k").status == 409
    clock.advance(601)
    assert svc.expire_holds() == 1
    assert svc.reserve(body("ben"), "k2").status == 201


def test_bug_ota_sync_lag_oversold_the_night_and_walked_guests():
    lags = {"ota_a": 5.0, "ota_b": 30.0}
    bug = channels.run(channels.ChannelSetup("bug", "free_sale", sync_lag_s=lags, rate_per_s=1.2))
    fix = channels.run(channels.ChannelSetup("fix", "central_holds", sync_lag_s=lags, rate_per_s=1.2))
    assert bug["walked"] > 0 and bug["confirmed"] > bug["capacity"]
    assert fix["walked"] == 0 and fix["confirmed"] <= fix["capacity"]


def test_bug_stale_search_cache_failed_bookings_at_confirm():
    bug = run(SimConfig("bug", event_lag_s=10.0, **SHORT))
    fix = run(SimConfig("fix", event_lag_s=10.0, read_repair=True, **SHORT))
    assert bug["counts"]["sold_out_stale_cache"] > fix["counts"]["sold_out_stale_cache"]
