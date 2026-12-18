"""Unit tests of the anti-corruption layer: translation, timeouts, status query, circuit breaker.

All on a fake clock: a "30 second hang" takes no real time.

Author: Animesh Kumar Dubey
"""

import pytest

from bank.adapters.legacy_switch import LegacySwitch
from bank.adapters.payments import (CLOSED, HALF_OPEN, OPEN, CircuitBreaker, LegacyPaymentGateway,
                                    to_legacy_beneficiary, to_legacy_reference, to_major_units)
from bank.clock import FakeClock
from bank.domain.errors import PaymentDeclined, PaymentUnavailable
from bank.domain.model import PayoutRequest

pytestmark = pytest.mark.unit


def acl(timeout_ms=1_000, breaker=False, query=True, **switch):
    clock = FakeClock(0)
    sw = LegacySwitch(clock.sleep_ms, **{"base_ms": 40.0, "tail_ms": 0.0, **switch})
    br = CircuitBreaker(clock, window=10, min_calls=4, failure_rate=0.5, open_ms=5_000) if breaker else None
    return clock, sw, br, LegacyPaymentGateway(sw, timeout_ms, br, query)


@pytest.mark.parametrize("amount, currency, text", [
    (1234, "USD", "12.34"), (5, "EUR", "0.05"), (100, "GBP", "1.00"), (1500, "JPY", "1500"), (0, "JPY", "0"),
    (123456789012345, "USD", "1234567890123.45")])
def test_minor_units_become_major_units_without_floats(amount, currency, text):
    assert to_major_units(amount, currency) == text


def test_references_are_12_characters_stable_and_distinct():
    refs = {to_legacy_reference(f"po_mxsafuuu_{i:06d}") for i in range(10_000)}
    assert len(refs) == 10_000
    assert all(len(r) == 12 and r[0] == "R" and r.isalnum() and r.isupper() for r in refs)
    assert to_legacy_reference("po_000001") == to_legacy_reference("po_000001")


def test_beneficiary_names_are_mapped_to_the_switch_alphabet():
    assert to_legacy_beneficiary("acme supplies_ltd") == "ACME-SUPPLIES-LTD"
    assert len(to_legacy_beneficiary("x" * 50)) == 20


def test_approved_payment_becomes_a_receipt_and_the_wire_format_is_exact():
    _, sw, _, gw = acl()
    receipt = gw.pay_out(PayoutRequest("po_1", "acme supplies", 1234, "USD"))
    assert receipt.external_ref == "TXN0000001"
    assert gw.translated == [(f"PAY|{to_legacy_reference('po_1')}|ACME-SUPPLIES|12.34|USD", "00|TXN0000001")]


@pytest.mark.parametrize("setup, error, reason", [
    (lambda sw: sw.declined_beneficiaries.add("BLOCKED"), PaymentDeclined, "do_not_honour"),
    (lambda sw: setattr(sw, "down", True), PaymentUnavailable, "switch_down"),
    (lambda sw: setattr(sw, "hang_ms", 30_000), PaymentUnavailable, "timeout"),
])
def test_legacy_answers_become_the_three_domain_outcomes(setup, error, reason):
    _, sw, _, gw = acl()
    setup(sw)
    with pytest.raises(error) as info:
        gw.pay_out(PayoutRequest("po_1", "blocked", 100, "USD"))
    assert info.value.reason == reason


def test_invalid_beneficiary_is_a_decline_not_an_outage():
    _, _, _, gw = acl()
    with pytest.raises(PaymentDeclined) as info:
        gw.pay_out(PayoutRequest("po_1", "bad/name", 100, "USD"))
    assert info.value.reason == "invalid_beneficiary"


def test_timeout_waits_only_the_deadline():
    clock, sw, _, gw = acl(timeout_ms=1_000)
    sw.hang_ms = 30_000
    with pytest.raises(PaymentUnavailable):
        gw.pay_out(PayoutRequest("po_1", "acme", 100, "USD"))
    assert clock.now_ms() == 1_000


def test_slow_call_is_processed_and_the_resume_asks_for_status_before_paying():
    _, sw, _, gw = acl(slow_prob=1.0, slow_ms=3_000)
    with pytest.raises(PaymentUnavailable):
        gw.pay_out(PayoutRequest("po_1", "acme", 100, "USD"))
    assert len(sw.payments) == 1  # the switch did pay; we just did not hear back
    sw.slow_prob = 0.0
    receipt = gw.pay_out(PayoutRequest("po_1", "acme", 100, "USD", resumed=True))
    assert receipt.external_ref == "TXN0000001" and len(sw.payments) == 1
    assert sw.calls == {"PAY": 1, "STAT": 1}


def test_resume_of_a_payment_the_switch_never_saw_sends_it():
    _, sw, _, gw = acl()
    gw.pay_out(PayoutRequest("po_9", "acme", 100, "USD", resumed=True))
    assert sw.calls == {"PAY": 1, "STAT": 1} and len(sw.payments) == 1


def test_breaker_opens_on_failure_rate_rejects_at_once_then_probes_and_closes():
    clock, sw, br, gw = acl(breaker=True)
    sw.hang_ms = 30_000
    for i in range(4):
        with pytest.raises(PaymentUnavailable):
            gw.pay_out(PayoutRequest(f"po_{i}", "acme", 100, "USD"))
    assert br.state == OPEN
    before = clock.now_ms()
    with pytest.raises(PaymentUnavailable) as info:
        gw.pay_out(PayoutRequest("po_x", "acme", 100, "USD"))
    assert info.value.reason == "circuit_open" and clock.now_ms() == before and br.rejected == 1
    clock.advance(5_000)
    sw.hang_ms = None
    gw.pay_out(PayoutRequest("po_y", "acme", 100, "USD"))  # the probe
    assert [t[2] for t in br.transitions] == [OPEN, HALF_OPEN, CLOSED]


def test_failed_probe_reopens_the_breaker():
    clock, sw, br, gw = acl(breaker=True)
    sw.down = True
    for i in range(4):
        with pytest.raises(PaymentUnavailable):
            gw.pay_out(PayoutRequest(f"po_{i}", "acme", 100, "USD"))
    clock.advance(5_000)
    with pytest.raises(PaymentUnavailable):
        gw.pay_out(PayoutRequest("po_probe", "acme", 100, "USD"))
    assert br.state == OPEN and br.transitions[-1][1:] == (HALF_OPEN, OPEN)


def test_only_one_probe_at_a_time_in_half_open():
    clock = FakeClock(0)
    br = CircuitBreaker(clock, window=4, min_calls=2, open_ms=10)
    br.record(False)
    br.record(False)
    clock.advance(10)
    assert br.allow() is True and br.allow() is False


def test_declines_never_open_the_breaker():
    _, sw, br, gw = acl(breaker=True)
    sw.declined_beneficiaries.add("BLOCKED")
    for i in range(20):
        with pytest.raises(PaymentDeclined):
            gw.pay_out(PayoutRequest(f"po_{i}", "blocked", 100, "USD"))
    assert br.state == CLOSED
