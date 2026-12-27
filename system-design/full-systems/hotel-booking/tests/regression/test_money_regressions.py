"""Named bugs around money and two requests at once: each test failed before its fix.

No threads and no sleeps: a second request (the sweeper, a cancel, another
date change) runs at one exact point inside the first, by wrapping the call
it has to interrupt. The last test does the same at random points, seeded.

Author: Animesh Kumar Dubey
"""

import itertools
import random
import threading

import pytest

from hotel.booking import BookingConfig
from hotel.payments import FakePaymentGateway, PaymentUnavailable
from tests.helpers import body, service

pytestmark = pytest.mark.regression

PAY_NOW = {"mode": "pay_now", "card": "tok_visa"}
AT_HOTEL = {"mode": "pay_at_hotel", "card": "tok_visa"}


def run_during(obj, name, action, when="after"):
    """The next call of ``obj.name`` also runs ``action`` once, just before or just after the real work."""
    real = getattr(obj, name)

    def wrapped(*a, **kw):
        setattr(obj, name, real)
        if when == "before":
            action()
        out = real(*a, **kw)
        if when == "after":
            action()
        return out
    setattr(obj, name, wrapped)


def row_and_net(svc, pay, rid):
    row = svc.inventory.for_reservation(rid).reservation(rid)
    return row["status"], row["charged_cents"], pay.net_for(rid)


def assert_money_and_rooms_agree(svc, pay):
    """The gateway holds exactly what every reservation row says, and the counters match the rows."""
    assert svc.retry_pending() == 0
    for store in svc.inventory.stores:
        for r in store.conn.execute("SELECT * FROM reservations"):
            owed = r["fee_cents"]
            if r["status"] == "confirmed" and r["payment_mode"] == "pay_now":
                owed += r["amount_cents"]
            assert (r["charged_cents"], pay.net_for(r["reservation_id"])) == (owed, owed), dict(r)
    audit = svc.audit()
    assert (audit["drift"], audit["over_allowance"], audit["double_charges"]) == (0, 0, 0)


# -- a payment whose answer never came -------------------------------------------------------
def test_bug_charge_behind_the_last_timeout_was_kept_and_the_retry_charged_again():
    svc, _, pay, _ = service()
    pay.fail_next(3, processed=False)
    pay.fail_next(1, processed=True)  # the fourth and last attempt takes the money, its answer is lost
    first = svc.reserve(body(), "k")  # used to answer 503 and keep 400.00
    if first.status == 503:
        svc.reserve(body(), "k")  # the retry we ask for: used to charge another 400.00
    assert sum(r["amount_cents"] for r in pay.records if r["op"] == "charge") == 40_000
    assert_money_and_rooms_agree(svc, pay)


def test_bug_charge_with_an_unknown_result_was_never_returned_after_an_outage():
    svc, _, pay, _ = service()
    pay.fail_next(1, processed=True)
    run_during(svc, "sleep", lambda: setattr(pay, "down", True))  # down before the status query
    assert svc.reserve(body(), "k").status == 503
    assert len(svc.pending_money) == 1  # nobody can say yet whether the card was charged
    pay.down = False
    assert_money_and_rooms_agree(svc, pay)
    assert svc.reserve(body(), "k").status == 201
    assert_money_and_rooms_agree(svc, pay)


def test_bug_unanswered_charge_was_kept_when_the_guest_switched_to_pay_at_hotel():
    svc, _, pay, _ = service()
    rid = svc.create_hold(body(), "h").body["reservation_id"]
    pay.fail_next(1, processed=True)
    run_during(svc, "sleep", lambda: setattr(pay, "down", True))
    assert svc.confirm_hold(rid, PAY_NOW).status == 503  # the hold is kept, the charge is unknown
    pay.down = False
    assert svc.confirm_hold(rid, AT_HOTEL).status == 200
    assert row_and_net(svc, pay, rid) == ("confirmed", 0, 0)


def test_bug_expired_hold_kept_the_charge_of_a_confirm_that_never_finished():
    svc, clock, pay, _ = service(config=BookingConfig(hold_ttl_s=60))
    rid = svc.create_hold(body(), "h").body["reservation_id"]
    svc.pay(svc.inventory.for_reservation(rid).reservation(rid), "pay_now", "tok_visa")  # then the process dies
    clock.advance(61)
    assert svc.expire_holds() == 1
    assert row_and_net(svc, pay, rid) == ("expired", 0, 0)


# -- a hold that ends while the payment runs ----------------------------------------------------
@pytest.mark.parametrize("route", ["reservations", "confirm"])
def test_bug_hold_swept_during_the_payment_was_a_500_and_kept_the_money(route):
    svc, clock, pay, _ = service(config=BookingConfig(hold_ttl_s=60))

    def sweep():
        clock.advance(61)
        assert svc.expire_holds() == 1
    if route == "reservations":
        run_during(pay, "charge", sweep)
        res = svc.reserve(body(), "k")
        rid = res.body["reservation_id"]
    else:
        rid = svc.create_hold(body(), "h").body["reservation_id"]
        run_during(pay, "charge", sweep)
        res = svc.confirm_hold(rid, PAY_NOW)
    assert (res.status, res.body["error"]) == (409, "hold_expired")
    assert row_and_net(svc, pay, rid) == ("expired", 0, 0)
    assert_money_and_rooms_agree(svc, pay)


def test_bug_hold_cancelled_during_the_payment_was_a_500_and_kept_the_money():
    svc, _, pay, _ = service()
    rid = svc.create_hold(body(), "h").body["reservation_id"]
    run_during(pay, "charge", lambda: svc.cancel(rid))
    res = svc.confirm_hold(rid, PAY_NOW)
    assert (res.status, res.body["error"]) == (409, "reservation_cancelled")
    assert row_and_net(svc, pay, rid) == ("cancelled", 0, 0)


def test_bug_two_confirms_with_different_payment_modes_kept_an_unused_charge():
    svc, _, pay, _ = service()
    rid = svc.create_hold(body(), "h").body["reservation_id"]
    run_during(pay, "charge", lambda: svc.confirm_hold(rid, AT_HOTEL))
    res = svc.confirm_hold(rid, PAY_NOW)
    assert res.status == 200 and res.body["payment_mode"] == "pay_at_hotel"  # the first commit decides
    assert row_and_net(svc, pay, rid) == ("confirmed", 0, 0)


@pytest.mark.parametrize("route", ["confirm", "reservations"])
@pytest.mark.parametrize("ended_by", ["cancel", "sweep", "paid at the hotel"])
def test_bug_hold_that_ended_before_a_charge_with_an_unknown_result_kept_the_money(ended_by, route):
    svc, clock, pay, _ = service(config=BookingConfig(hold_ttl_s=60))
    rid = svc.create_hold(body(), "k").body["reservation_id"]
    pay.fail_next(1, processed=False)

    def hold_ends():  # in the first backoff: whoever ends the hold finds no charge yet
        run_during(svc, "sleep", lambda: setattr(pay, "down", True))
        if ended_by == "cancel":
            svc.cancel(rid)
        elif ended_by == "sweep":
            clock.advance(61)
            svc.expire_holds()
        else:
            svc.confirm_hold(rid, AT_HOTEL)
        pay.fail_next(1, processed=True)  # the second attempt takes the money, then the gateway goes down
    run_during(svc, "sleep", hold_ends)
    svc.confirm_hold(rid, PAY_NOW) if route == "confirm" else svc.reserve(body(), "k")
    assert pay.net_for(rid) == 40_000 and pay.down
    pay.down = False
    assert_money_and_rooms_agree(svc, pay)
    assert pay.net_for(rid) == 0


def test_bug_twin_confirm_refunded_a_booking_that_was_cancelled_for_a_fee():
    svc, _, pay, box = service()
    box["d"] = "2027-04-29"  # inside the fee window: one night is the whole one-night stay
    rid = svc.create_hold(body(co="2027-05-01"), "h").body["reservation_id"]

    def twin_confirms_and_guest_cancels():
        assert svc.confirm_hold(rid, PAY_NOW).status == 200
        assert svc.cancel(rid).body["fee_cents"] == 20_000
    run_during(pay, "charge", twin_confirms_and_guest_cancels)
    assert svc.confirm_hold(rid, PAY_NOW).status == 409
    assert row_and_net(svc, pay, rid) == ("cancelled", 20_000, 20_000)


# -- a release that decides on an old copy of the row ----------------------------------------------
def test_bug_sweeper_expired_a_booking_that_was_confirmed_and_paid_a_moment_before():
    svc, clock, pay, _ = service(config=BookingConfig(hold_ttl_s=60))
    rid = svc.create_hold(body(), "h").body["reservation_id"]
    store = svc.inventory.for_reservation(rid)
    row = store.reservation(rid)
    svc.pay(row, "pay_now", "tok_visa")
    # a request that read the clock in time commits between the sweeper's list and its release
    run_during(store, "release", lambda: store.confirm(rid, "pay_now", row["amount_cents"], 59.9), when="before")
    clock.advance(60)
    assert svc.expire_holds() == 0
    assert row_and_net(svc, pay, rid) == ("confirmed", 40_000, 40_000)


def test_bug_cancel_that_raced_a_confirm_refunded_nothing():
    svc, _, pay, _ = service()
    rid = svc.create_hold(body(), "h").body["reservation_id"]
    store = svc.inventory.for_reservation(rid)
    run_during(store, "release", lambda: svc.confirm_hold(rid, PAY_NOW), when="before")
    res = svc.cancel(rid)
    assert (res.status, res.body["refund_cents"]) == (200, 40_000)
    assert row_and_net(svc, pay, rid) == ("cancelled", 0, 0)


def test_bug_payment_failure_released_a_booking_its_twin_had_confirmed():
    svc, _, pay, _ = service()

    def twin_confirms_then_outage(row, mode, card):
        del svc.pay  # only this one call is replaced
        assert svc.confirm_hold(row["reservation_id"], PAY_NOW).status == 200
        raise PaymentUnavailable("no answer")
    svc.pay = twin_confirms_then_outage
    res = svc.reserve(body(), "k")
    assert res.status == 201 and res.body["status"] == "confirmed"
    assert_money_and_rooms_agree(svc, pay)


# -- fees and date changes ---------------------------------------------------------------------------
def test_bug_second_late_change_gave_the_first_fee_back():
    svc, _, pay, box = service()
    rid = svc.reserve(body(), "k").body["reservation_id"]
    box["d"] = "2027-04-28"  # 2 days before check-in: every change costs one night (200.00)
    svc.modify(rid, "2027-04-30", "2027-05-02")
    twice = svc.modify(rid, "2027-04-30", "2027-05-02").body
    assert (twice["fee_cents"], twice["charged_cents"]) == (40_000, 80_000)
    late = svc.cancel(rid).body
    assert (late["fee_cents"], late["charged_cents"], late["refund_cents"]) == (60_000, 60_000, 20_000)
    assert pay.net_for(rid) == 60_000


def test_bug_moving_the_stay_out_of_the_fee_window_made_the_fee_disappear():
    svc, _, pay, box = service()
    rid = svc.reserve(body(), "k").body["reservation_id"]
    box["d"] = "2027-04-28"
    assert svc.modify(rid, "2027-05-02", "2027-05-04").body["rule"] == "one_night"
    out = svc.cancel(rid).body  # free by now, but the fee of the late change is spent
    assert (out["rule"], out["fee_cents"], out["refund_cents"]) == ("free", 20_000, 32_000)
    assert pay.net_for(rid) == 20_000


def test_bug_pay_at_hotel_row_forgot_the_fee_of_an_earlier_change():
    svc, _, pay, box = service()
    rid = svc.reserve(body(mode="pay_at_hotel"), "k").body["reservation_id"]
    box["d"] = "2027-04-28"
    svc.modify(rid, "2027-04-30", "2027-05-02")
    out = svc.cancel(rid).body
    assert (out["fee_cents"], out["charged_cents"]) == (40_000, 40_000)
    assert pay.net_for(rid) == 40_000


@pytest.mark.parametrize("when", ["before", "after"])
def test_bug_two_date_changes_at_once_charged_from_the_same_old_total(when):
    svc, _, pay, _ = service()
    rid = svc.reserve(body(), "k").body["reservation_id"]
    store = svc.inventory.for_reservation(rid)
    run_during(store, "modify", lambda: svc.modify(rid, "2027-05-02", "2027-05-03"), when)
    assert svc.modify(rid, "2027-05-01", "2027-05-04").status == 200
    assert_money_and_rooms_agree(svc, pay)


def test_the_fee_of_a_date_change_is_decided_again_when_another_change_came_first():
    svc, _, pay, box = service()
    box["d"] = "2027-04-28"
    rid = svc.reserve(body(ci="2027-05-02", co="2027-05-04"), "k").body["reservation_id"]  # 4 days ahead: free
    store = svc.inventory.for_reservation(rid)
    run_during(store, "modify", lambda: svc.modify(rid, "2027-04-30", "2027-05-01"), when="before")
    res = svc.modify(rid, "2027-05-01", "2027-05-02").body  # by now the stay starts in 2 days
    assert (res["rule"], res["fee_cents"]) == ("one_night", 20_000)
    assert_money_and_rooms_agree(svc, pay)


@pytest.mark.parametrize("when", ["before", "after"])
def test_bug_cancel_during_a_date_change_was_charged_the_difference(when):
    svc, _, pay, _ = service()
    rid = svc.reserve(body(ci="2027-05-02", co="2027-05-03"), "k").body["reservation_id"]
    store = svc.inventory.for_reservation(rid)
    run_during(store, "modify", lambda: svc.cancel(rid), when)
    res = svc.modify(rid, "2027-05-02", "2027-05-04")
    assert res.status == (409 if when == "before" else 200)
    assert row_and_net(svc, pay, rid) == ("cancelled", 0, 0)


# -- keys --------------------------------------------------------------------------------------------
def test_bug_key_used_for_a_hold_booked_the_old_stay_for_another_body():
    svc, _, pay, _ = service()
    assert svc.create_hold(body(co="2027-05-01"), "k").status == 201
    other = body(ci="2027-05-02", co="2027-05-04", rooms=3)
    for res in (svc.create_hold(other, "k"), svc.reserve(other, "k")):
        assert (res.status, res.body["error"]) == (422, "idempotency_key_reused")
    assert pay.records == []
    res = svc.reserve(body(co="2027-05-01"), "k")  # the same body: pays for and confirms that hold
    assert res.status == 201 and res.body["check_out"] == "2027-05-01"


def test_bug_retry_after_a_503_replayed_a_hold_that_had_ended_during_the_payment():
    svc, clock, pay, _ = service(config=BookingConfig(hold_ttl_s=60))

    def swept_then_outage(row, mode, card):
        del svc.pay
        clock.advance(61)
        assert svc.expire_holds() == 1
        raise PaymentUnavailable("no answer")
    svc.pay = swept_then_outage
    assert svc.reserve(body(), "k").status == 503  # "try again with the same Idempotency-Key"
    assert svc.reserve(body(), "k").status == 201  # used to be 409 reservation_expired, for ever
    assert_money_and_rooms_agree(svc, pay)


def test_bug_late_first_request_overwrote_the_answer_of_the_one_that_took_over():
    svc, clock, pay, _ = service()

    def takeover():
        clock.advance(31)  # the lease of 30 s is over: a retry takes the key
        assert svc.reserve(body(), "k").status == 201
        rid = svc.my_bookings("ana", "primary")["reservations"][0]["reservation_id"]
        svc.cancel(rid)
    run_during(pay, "charge", takeover)
    assert svc.reserve(body(), "k").status == 409
    assert svc.reserve(body(), "k").status == 201  # the stored answer is the one the client got first
    assert_money_and_rooms_agree(svc, pay)


# -- random interleavings ------------------------------------------------------------------------------
class Turns:
    """Runs requests on threads, one at a time, and changes over at random calls (seeded, so repeatable)."""

    def __init__(self, seed: int) -> None:
        self.rng = random.Random(seed)
        self.tasks: list[dict] = []
        self.errors: list[BaseException] = []
        self.back = threading.Semaphore(0)

    def add(self, fn) -> None:
        task = {"go": threading.Semaphore(0), "done": False}

        def main() -> None:
            task["go"].acquire()
            try:
                fn()
            except BaseException as err:  # noqa: BLE001 - reported by the test
                self.errors.append(err)
            task["done"] = True
            self.back.release()
        task["thread"] = threading.Thread(target=main, daemon=True)
        task["thread"].start()
        self.tasks.append(task)

    def pause(self) -> None:
        """Called inside a request: let another one run first."""
        me = next((t for t in self.tasks if t["thread"] is threading.current_thread()), None)
        if me is not None:
            self.back.release()
            me["go"].acquire()

    def wrap(self, obj, names) -> None:
        for name in names:
            real = getattr(obj, name)

            def call(*a, _real=real, **kw):
                self.pause()
                out = _real(*a, **kw)
                self.pause()
                return out
            setattr(obj, name, call)

    def run(self) -> None:
        while waiting := [t for t in self.tasks if not t["done"]]:
            self.rng.choice(waiting)["go"].release()
            self.back.acquire()


def interleave(seed: int) -> None:
    rng = random.Random(seed)
    gateway = FakePaymentGateway(seed=seed, timeout_rate=rng.choice((0.0, 0.3, 0.7)))
    svc, clock, pay, box = service(rooms=2, payments=gateway, config=BookingConfig(hold_ttl_s=40))
    box["d"] = rng.choice(("2027-04-20", "2027-04-28"))
    rids = [svc.create_hold(body("ana", co="2027-05-01"), "h").body["reservation_id"]]
    booked = svc.reserve(body("ben", mode=rng.choice(("pay_now", "pay_at_hotel"))), "b").body.get("reservation_id")
    rids += [booked] if booked else []
    stays = (("2027-04-30", "2027-05-02"), ("2027-05-01", "2027-05-04"), ("2027-05-03", "2027-05-04"))
    turns = Turns(seed)

    def tick():
        clock.advance(rng.choice((1, 20, 45)))
        svc.expire_holds()
        svc.retry_pending()

    def outage():
        pay.down = not pay.down
    for _ in range(rng.randint(3, 7)):
        rid, mode = rng.choice(rids), rng.choice((PAY_NOW, AT_HOTEL))
        guest, stay = rng.choice(("ana", "cleo")), rng.choice(stays)
        turns.add(rng.choice((
            lambda rid=rid, mode=mode: svc.confirm_hold(rid, mode),
            lambda rid=rid: svc.cancel(rid),
            lambda rid=rid, stay=stay: svc.modify(rid, *stay),
            lambda guest=guest, stay=stay: svc.reserve(body(guest, *stay), f"k-{guest}-{stay[0]}"),
            tick, outage)))
    turns.wrap(pay, ("charge", "guarantee", "refund", "charge_guaranteed", "lookup"))
    turns.wrap(svc.inventory.for_hotel("lis-007"), ("hold", "confirm", "release", "modify", "reservation"))
    turns.wrap(svc.idem, ("begin", "finish"))
    turns.run()
    assert turns.errors == []
    pay.down, pay.timeout_rate = False, 0.0
    clock.advance(100)
    svc.expire_holds()  # every hold that nobody confirmed ends, and its charge goes back
    assert_money_and_rooms_agree(svc, pay)


@pytest.mark.parametrize("block", range(4))
def test_random_interleavings_keep_the_money_and_the_rooms_in_step(block):
    for seed in itertools.islice(itertools.count(block * 100), 100):
        try:
            interleave(seed)
        except AssertionError as err:
            raise AssertionError(f"seed {seed}: {err}") from err
