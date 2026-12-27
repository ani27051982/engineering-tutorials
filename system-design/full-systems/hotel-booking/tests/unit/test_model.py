"""Unit tests: stay dates, fingerprints, the cancellation policy and the payment gateway.

Author: Animesh Kumar Dubey
"""

import pytest

from hotel.booking import CancellationPolicy
from hotel.idempotency import IdempotencyStore
from hotel.model import MAX_NIGHTS, InvalidStay, add_days, fingerprint, nights
from hotel.payments import Declined, FakePaymentGateway, PaymentTimeout, PaymentUnavailable

pytestmark = pytest.mark.unit


def test_nights_are_check_in_inclusive_and_check_out_exclusive():
    assert nights("2027-04-30", "2027-05-03") == ["2027-04-30", "2027-05-01", "2027-05-02"]


@pytest.mark.parametrize("ci,co", [("2027-05-03", "2027-05-03"), ("2027-05-03", "2027-05-01"),
                                   ("2027-13-01", "2027-13-02"), (None, "2027-05-01"),
                                   ("2027-W17-5", "2027-05-03"), ("2027-W17-5", "2027-W17-7"),
                                   ("2027-01-01", add_days("2027-01-01", MAX_NIGHTS + 1))])
def test_invalid_stays_are_refused(ci, co):
    with pytest.raises(InvalidStay):
        nights(ci, co)


def test_fingerprint_ignores_key_order():
    assert fingerprint({"a": 1, "b": [1, 2]}) == fingerprint({"b": [1, 2], "a": 1})
    assert fingerprint({"a": 1}) != fingerprint({"a": 2})


@pytest.mark.parametrize("today,fee,rule", [("2027-04-20", 0, "free"), ("2027-04-29", 0, "free"),
                                            ("2027-04-30", 16_000, "one_night"),
                                            ("2027-05-02", 16_000, "one_night"),
                                            ("2027-05-03", None, "stay_started")])
def test_cancellation_policy_is_free_until_three_days_before(today, fee, rule):
    assert CancellationPolicy(3).assess(today, "2027-05-02", 16_000) == (fee, rule)


def test_gateway_deduplicates_by_key_and_lookup_finds_a_charge_hidden_by_a_timeout():
    g = FakePaymentGateway()
    g.fail_next(1, processed=True)
    with pytest.raises(PaymentTimeout):
        g.charge("k", "r", 100, "tok_visa")
    assert g.lookup("k")["amount_cents"] == 100
    assert g.charge("k", "r", 100, "tok_visa")["replayed"] is True
    assert g.net_for("r") == 100 and g.double_charges() == 0


def test_gateway_without_keys_charges_twice_on_a_blind_retry():
    g = FakePaymentGateway(idempotent=False)
    g.fail_next(1, processed=True)
    with pytest.raises(PaymentTimeout):
        g.charge("k", "r", 100, "tok_visa")
    g.charge("k", "r", 100, "tok_visa")
    assert g.net_for("r") == 200 and g.double_charges() == 1


def test_gateway_declines_and_outages_move_no_money():
    g = FakePaymentGateway()
    with pytest.raises(Declined):
        g.charge("k1", "r", 100, "tok_declined")
    g.down = True
    with pytest.raises(PaymentUnavailable):
        g.charge("k2", "r", 100, "tok_visa")
    assert g.records == []


def test_idempotency_store_states():
    s = IdempotencyStore(lease_s=10)
    assert s.begin("ana", "k", "fp1", now=0.0)[0] == "new"
    assert s.begin("ana", "k", "fp1", now=1.0)[0] == "in_progress"
    assert s.begin("ana", "k", "fp2", now=1.0)[0] == "mismatch"
    assert s.begin("bob", "k", "fp2", now=1.0)[0] == "new"  # keys are per guest
    s.finish("ana", "k", 201, {"reservation_id": "x"})
    assert s.begin("ana", "k", "fp1", now=2.0) == ("replay", {"status": 201, "body": {"reservation_id": "x"}})
    s.abandon("bob", "k")
    assert s.begin("bob", "k", "fp2", now=2.0)[0] == "new"


def test_idempotency_lease_lets_a_retry_take_over_a_crashed_request():
    s = IdempotencyStore(lease_s=10)
    s.begin("ana", "k", "fp", now=0.0)
    assert s.begin("ana", "k", "fp", now=9.0)[0] == "in_progress"
    assert s.begin("ana", "k", "fp", now=10.5)[0] == "new"
    assert s.takeovers == 1


def test_an_old_claim_can_neither_finish_nor_abandon_a_key_that_was_taken_over():
    s = IdempotencyStore(lease_s=10)
    old = s.begin("ana", "k", "fp", now=0.0)[1]["claim"]
    new = s.begin("ana", "k", "fp", now=11.0)[1]["claim"]
    assert s.finish("ana", "k", 409, {"error": "late"}, old) is False
    s.abandon("ana", "k", old)
    assert s.begin("ana", "k", "fp", now=12.0)[0] == "in_progress"
    assert s.finish("ana", "k", 201, {"ok": 1}, new) is True
    assert s.finish("ana", "k", 409, {"error": "late"}) is False  # a stored answer never changes
    assert s.begin("ana", "k", "fp", now=13.0)[1]["status"] == 201


def test_keys_are_deleted_after_a_day_but_not_while_their_request_runs():
    s = IdempotencyStore(lease_s=30)
    s.begin("ana", "done", "fp", now=0.0)
    s.finish("ana", "done", 201, {})
    s.begin("ana", "crashed", "fp", now=0.0)
    assert s.purge(now=86_400.0) == 0
    s.begin("ana", "crashed", "fp", now=86_390.0)  # a retry took it over: its lease runs until 86,420
    assert s.purge(now=86_401.0) == 1 and s.count() == {"in_progress": 1}
    assert s.purge(now=86_421.0) == 1 and s.count() == {}
