"""The payment port's contract, run against the fake and the anti-corruption layer over the legacy switch.

What the core relies on, and so what every payment adapter must do:

* an approved payment returns a :class:`PayoutReceipt` for that payout id;
* a refusal raises :class:`PaymentDeclined` (money did not leave);
* "we do not know" raises :class:`PaymentUnavailable` (money may have left);
* a **resumed** request for a payout id pays at most once in total, whatever
  happened to the first request.

The fake is what the core's unit tests use; this suite is why that is safe.

Author: Animesh Kumar Dubey
"""

import pytest

from bank.adapters.legacy_switch import LegacySwitch
from bank.adapters.payments import FakePaymentGateway, LegacyPaymentGateway, to_legacy_beneficiary, to_legacy_reference
from bank.clock import FakeClock
from bank.domain.errors import PaymentDeclined, PaymentUnavailable
from bank.domain.model import PayoutReceipt, PayoutRequest

pytestmark = pytest.mark.contract


class Harness:
    def __init__(self, gateway, decline, outage, slow, paid_count):
        self.gateway, self.decline, self.outage, self.slow, self.paid_count = gateway, decline, outage, slow, paid_count


def fake():
    gw = FakePaymentGateway()

    def outage(on):
        gw.available = not on

    real_pay_out = FakePaymentGateway.pay_out

    def answer_lost(request):  # it pays, then the answer is lost on the way back
        real_pay_out(gw, request)
        raise PaymentUnavailable("timeout")

    def slow(on):
        gw.pay_out = answer_lost if on else real_pay_out.__get__(gw)

    return Harness(gw, gw.decline_beneficiaries.add, outage, slow, gw.paid_count)


def legacy():
    clock = FakeClock(0)
    sw = LegacySwitch(clock.sleep_ms, base_ms=40, tail_ms=0)
    gw = LegacyPaymentGateway(sw, timeout_ms=1_000)

    def outage(on):
        sw.hang_ms = 30_000 if on else None

    def slow(on):
        sw.slow_prob = 1.0 if on else 0.0

    return Harness(gw, lambda b: sw.declined_beneficiaries.add(to_legacy_beneficiary(b)), outage, slow,
                   lambda pid: sw.paid_refs().count(to_legacy_reference(pid)))


@pytest.fixture(params=[fake, legacy], ids=["fake", "legacy-acl"])
def h(request):
    return request.param()


def test_approved_payment_returns_a_receipt_for_that_payout(h):
    receipt = h.gateway.pay_out(PayoutRequest("po_000001", "acme supplies", 1_234, "USD"))
    assert isinstance(receipt, PayoutReceipt) and receipt.payout_id == "po_000001" and receipt.external_ref
    assert h.paid_count("po_000001") == 1


def test_a_refusal_is_payment_declined_and_nothing_is_paid(h):
    h.decline("blocked co")
    with pytest.raises(PaymentDeclined):
        h.gateway.pay_out(PayoutRequest("po_000002", "blocked co", 100, "USD"))
    assert h.paid_count("po_000002") == 0


def test_an_outage_is_payment_unavailable(h):
    h.outage(True)
    with pytest.raises(PaymentUnavailable):
        h.gateway.pay_out(PayoutRequest("po_000003", "acme", 100, "USD"))
    h.outage(False)
    h.gateway.pay_out(PayoutRequest("po_000003", "acme", 100, "USD", resumed=True))
    assert h.paid_count("po_000003") == 1


def test_a_resumed_request_after_success_pays_nothing_more(h):
    first = h.gateway.pay_out(PayoutRequest("po_000004", "acme", 100, "USD"))
    again = h.gateway.pay_out(PayoutRequest("po_000004", "acme", 100, "USD", resumed=True))
    assert again.external_ref == first.external_ref and h.paid_count("po_000004") == 1


def test_a_resumed_request_after_an_unanswered_payment_pays_at_most_once(h):
    h.slow(True)
    with pytest.raises(PaymentUnavailable):
        h.gateway.pay_out(PayoutRequest("po_000005", "acme", 100, "USD"))
    h.slow(False)
    h.gateway.pay_out(PayoutRequest("po_000005", "acme", 100, "USD", resumed=True))
    assert h.paid_count("po_000005") == 1


@pytest.mark.parametrize("currency, amount", [("USD", 1), ("EUR", 99_999), ("GBP", 100), ("INR", 50), ("JPY", 1_500)])
def test_every_supported_currency_is_accepted(h, currency, amount):
    assert h.gateway.pay_out(PayoutRequest(f"po_{currency}", "acme", amount, currency)).external_ref
