"""Adapters behind the ``PaymentGateway`` port: a fake, and an anti-corruption layer for the legacy switch.

:class:`LegacyPaymentGateway` is the **anti-corruption layer** (ACL): it is
the only code that knows the legacy switch's language, and it keeps that
language out of the core.

* **Translation, out.** A :class:`PayoutRequest` in cents becomes
  ``PAY|R0A1B2C3D4E5|ACME-SUPPLIES|12.34|USD`` (major units, upper-case
  beneficiary, our payout id hashed to the switch's 12-character reference).
* **Translation, back.** ``00`` becomes a :class:`PayoutReceipt`; ``05``,
  ``13``, ``14``, ``30`` and ``51`` become :class:`PaymentDeclined` with a
  domain reason; ``91``, ``96``, an unknown code or a timeout become
  :class:`PaymentUnavailable`. The core only ever sees those three.
* **Names it cannot say.** A beneficiary that is longer than the switch's 20
  characters, or that contains the ``|`` that separates its fields, is
  declined here and never sent: a name cut to 20 characters can be somebody
  else's (``test_a_name_longer_than_the_field_is_declined_not_cut``).
* **Timeouts.** Every call has a deadline (``timeout_ms``). A timeout is not
  a "no": the switch may have paid. So a **resumed** payout first asks
  ``STAT|ref`` and only sends ``PAY`` if the switch has never heard of it.
  That turns a switch without idempotency into a port that pays at most
  once per payout id (``test_resumed_payout_without_status_query_pays_twice``),
  as long as two calls for it never overlap. The core sees to that with a
  claim that runs out (``claim_ends_ms``); this adapter does its part and
  sends no ``PAY`` whose deadline lies after the end of the claim.
* **Circuit breaker.** When half of the last calls failed, stop calling for
  ``open_ms`` and answer :class:`PaymentUnavailable` ("circuit_open") at
  once, then let one probe through. A declined payment is a correct answer,
  not a failure, and never opens the breaker.

:class:`FakePaymentGateway` is the in-memory adapter the core's unit tests
use. Both pass ``tests/contract/test_payment_contract.py``, which is what
makes the fast fake a trustworthy stand-in.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import hashlib
import threading
from collections import deque

from bank.adapters.legacy_switch import LegacySwitch, LegacyTimeout
from bank.domain.errors import PaymentDeclined, PaymentUnavailable
from bank.domain.model import CURRENCY_EXPONENT, PayoutReceipt, PayoutRequest
from bank.domain.ports import Clock

#: Legacy response code -> (outcome, domain reason). This table *is* the translation.
RESPONSE_CODES: dict[str, tuple[str, str]] = {
    "00": ("approved", "approved"),
    "05": ("declined", "do_not_honour"),
    "13": ("declined", "invalid_amount"),
    "14": ("declined", "invalid_beneficiary"),
    "30": ("declined", "format_error"),
    "51": ("declined", "beneficiary_bank_refused"),
    "91": ("unavailable", "switch_down"),
    "96": ("unavailable", "switch_error"),
}

CLOSED, OPEN, HALF_OPEN = "closed", "open", "half_open"


def to_major_units(amount: int, currency: str) -> str:
    """1234 USD cents -> ``"12.34"``; 1500 JPY -> ``"1500"``. Integer arithmetic, never a float."""
    exp = CURRENCY_EXPONENT[currency]
    if exp == 0:
        return str(amount)
    whole, frac = divmod(amount, 10 ** exp)
    return f"{whole}.{frac:0{exp}d}"


def to_legacy_reference(payout_id: str) -> str:
    """Our payout id as a legacy reference: ``R`` + 11 base-36 characters of its SHA-256 (12 in all).

    The switch accepts at most 12 characters, and our ids (``po_mxsafuuu_000001``)
    are longer. The mapping is deterministic, so a later ``STAT`` finds the same
    payment without storing anything (``test_long_payout_id_is_mapped_to_a_12_character_reference``).
    """
    n = int.from_bytes(hashlib.sha256(payout_id.encode()).digest()[:8], "big")
    digits = ""
    for _ in range(11):
        n, r = divmod(n, 36)
        digits += "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ"[r]
    return "R" + digits


def to_legacy_beneficiary(beneficiary: str) -> str:
    """The switch wants ``[A-Z0-9-]{1,20}``: upper-case, spaces and underscores to dashes.

    Other characters are left for the switch to refuse with code 14. A name that is too long or contains
    the field separator raises :class:`PaymentDeclined`: it must not be cut, and must not break the message.
    """
    name = beneficiary.upper().replace(" ", "-").replace("_", "-")
    if len(name) > 20 or "|" in name:
        raise PaymentDeclined("invalid_beneficiary")
    return name


class CircuitBreaker:
    """Failure-rate breaker over the last ``window`` calls (needs ``min_calls``), open for ``open_ms``."""

    def __init__(self, clock: Clock, window: int = 20, min_calls: int = 10, failure_rate: float = 0.5,
                 open_ms: float = 5_000) -> None:
        self.clock = clock
        self.window, self.min_calls, self.failure_rate, self.open_ms = window, min_calls, failure_rate, open_ms
        self.state = CLOSED
        self.opened_at = 0.0
        self.results: deque[bool] = deque(maxlen=window)
        self.transitions: list[tuple[float, str, str]] = []
        self.rejected = 0
        self._probe_in_flight = False
        self._generation = 0  # goes up with every change of state
        self._lock = threading.Lock()

    def _move(self, to: str) -> None:
        self.transitions.append((self.clock.now_ms(), self.state, to))
        self.state = to
        self._generation += 1

    def allow(self) -> bool:
        """May a call go through now? (Open: no, until ``open_ms`` passed; then one probe.)"""
        return self.enter() is not None

    def enter(self) -> int | None:
        """Like :meth:`allow`, but returns a ticket for :meth:`record`, or None when the call is refused."""
        with self._lock:
            if self.state == OPEN and self.clock.now_ms() - self.opened_at >= self.open_ms:
                self._move(HALF_OPEN)
            if self.state == CLOSED:
                return self._generation
            if self.state == HALF_OPEN and not self._probe_in_flight:
                self._probe_in_flight = True
                return self._generation
            self.rejected += 1
            return None

    def record(self, ok: bool, ticket: int | None = None) -> None:
        """Record the outcome of a call that was allowed.

        With a ticket, a call that was let through before the last change of state is ignored: it says
        nothing about the switch now, and must not be taken for the probe.
        """
        with self._lock:
            if ticket is not None and ticket != self._generation:
                return
            if self.state == HALF_OPEN:
                self._probe_in_flight = False
                if ok:
                    self.results.clear()
                    self._move(CLOSED)
                else:
                    self.opened_at = self.clock.now_ms()
                    self._move(OPEN)
                return
            if self.state != CLOSED:
                return
            self.results.append(ok)
            failures = self.results.count(False)
            if len(self.results) >= self.min_calls and failures / len(self.results) >= self.failure_rate:
                self.opened_at = self.clock.now_ms()
                self._move(OPEN)


class LegacyPaymentGateway:
    """The anti-corruption layer: the ``PaymentGateway`` port on top of :class:`LegacySwitch`."""

    kind = "legacy-acl"

    def __init__(self, switch: LegacySwitch, timeout_ms: float = 1_000, breaker: CircuitBreaker | None = None,
                 query_before_retry: bool = True, clock: Clock | None = None) -> None:
        """``clock`` is needed to honour ``claim_ends_ms``; without one the claim is not checked here."""
        self.switch = switch
        self.clock = clock
        self.timeout_ms = timeout_ms
        self.breaker = breaker
        self.query_before_retry = query_before_retry
        # the last (request line, answer line) pairs, for the worked example and for debugging
        self.translated: deque[tuple[str, str]] = deque(maxlen=1_000)
        self._lock = threading.Lock()

    def pay_out(self, request: PayoutRequest) -> PayoutReceipt:
        """Pay at most once per payout id; translate every answer into the domain's three outcomes."""
        if not request.resumed:
            self._pay_line(request)  # a name we cannot send, or a claim that has run out, is not the switch's fault
        ticket = None
        if self.breaker is not None:
            ticket = self.breaker.enter()
            if ticket is None:
                raise PaymentUnavailable("circuit_open")
        ok = False
        try:
            if request.resumed and self.query_before_retry:
                outcome, detail = self._call(f"STAT|{to_legacy_reference(request.payout_id)}")
                if outcome == "approved":
                    ok = True
                    return PayoutReceipt(request.payout_id, detail)
                if outcome == "declined":
                    ok = True
                    raise PaymentDeclined(detail)
                if outcome != "unknown":
                    raise PaymentUnavailable(detail)
                ok = True  # the switch answers; if no PAY follows, that was a good call
            line = self._pay_line(request)
            ok = False
            outcome, detail = self._call(line)
            if outcome == "approved":
                ok = True
                return PayoutReceipt(request.payout_id, detail)
            if outcome == "declined":
                ok = True
                raise PaymentDeclined(detail)
            raise PaymentUnavailable(detail)
        except LegacyTimeout:
            raise PaymentUnavailable("timeout") from None
        finally:
            if self.breaker is not None:
                self.breaker.record(ok, ticket)

    def _pay_line(self, request: PayoutRequest) -> str:
        """The PAY message; raises instead if the name cannot be sent or the claim ends before our deadline."""
        line = "|".join(("PAY", to_legacy_reference(request.payout_id), to_legacy_beneficiary(request.beneficiary),
                         to_major_units(request.amount, request.currency), request.currency))
        if (self.clock is not None and request.claim_ends_ms is not None
                and self.clock.now_ms() + self.timeout_ms > request.claim_ends_ms):
            raise PaymentUnavailable("claim_expired")
        return line

    def _call(self, line: str) -> tuple[str, str]:
        """One round trip; returns (approved|declined|unavailable|unknown, receipt or reason)."""
        answer = self.switch.call(line, self.timeout_ms)
        with self._lock:
            self.translated.append((line, answer))
        code, _, detail = answer.partition("|")
        if code == "00":
            return "approved", detail
        if code == "25":
            return "unknown", "not_found"
        outcome, reason = RESPONSE_CODES.get(code, ("unavailable", f"unknown_code_{code}"))
        return outcome, reason


class FakePaymentGateway:
    """In-memory payment port for fast tests: idempotent by payout id, scriptable declines and outages."""

    kind = "fake"

    def __init__(self) -> None:
        self.receipts: dict[str, PayoutReceipt] = {}
        self.declined: dict[str, str] = {}
        self.decline_beneficiaries: set[str] = set()
        self.available = True
        self.calls = 0
        self._lock = threading.Lock()

    def pay_out(self, request: PayoutRequest) -> PayoutReceipt:
        """Same request twice: same receipt, paid once."""
        with self._lock:
            self.calls += 1
            if not self.available:
                raise PaymentUnavailable("fake_down")
            if request.payout_id in self.receipts:
                return self.receipts[request.payout_id]
            if request.payout_id in self.declined or request.beneficiary in self.decline_beneficiaries:
                self.declined[request.payout_id] = "do_not_honour"
                raise PaymentDeclined("do_not_honour")
            receipt = PayoutReceipt(request.payout_id, f"FAKE{len(self.receipts) + 1:07d}")
            self.receipts[request.payout_id] = receipt
            return receipt

    def paid_count(self, payout_id: str) -> int:
        """How many times money left for this payout (0 or 1)."""
        return int(payout_id in self.receipts)
