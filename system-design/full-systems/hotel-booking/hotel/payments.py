"""A fake payment gateway with the behaviour that matters: idempotency keys, timeouts, declines, outages.

Two ways to pay are modelled, as most hotel sites offer them:

* **pay now**: the full amount is charged when the booking is confirmed;
  a cancellation refunds what the policy allows.
* **pay at the hotel**: nothing is charged now, but the card is
  *guaranteed* (verified, kind ``guarantee``, amount 0) so a late
  cancellation or a no-show can be charged one night later.

The gateway deduplicates by idempotency key, as real payment APIs do: a
retry with the same key returns the first charge instead of making a
second one. ``idempotent=False`` switches that off, to show the double
charge a blind retry causes when a timeout hid a charge that did go through.

Timeouts are the interesting failure: with ``timeout_rate`` a call raises
:class:`PaymentTimeout`, and with probability ``processed_on_timeout`` the
charge was made anyway (the answer was lost, not the request). The caller
cannot tell which, so it retries with the same key, or asks ``lookup(key)``
first. During an outage (``down``) the status query gets no answer either.
What the model leaves out: here "no record" means the charge will not come;
at a real provider it can still be on its way, so ask again later (or cancel
by key) before you treat it as never made.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import itertools
import random
import threading
from collections import Counter as Tally

#: Card tokens the fake bank always declines.
DECLINED_CARDS = frozenset({"tok_declined", "tok_insufficient_funds"})


class PaymentTimeout(Exception):
    """No answer in time: the charge may or may not have happened."""


class PaymentUnavailable(Exception):
    """The gateway refused the call (outage): nothing happened."""


class Declined(Exception):
    """The bank said no: nothing was charged."""


class FakePaymentGateway:
    """Charges, guarantees and refunds kept in memory, with injectable faults. Thread-safe."""

    def __init__(self, seed: int = 11, timeout_rate: float = 0.0, processed_on_timeout: float = 0.5,
                 idempotent: bool = True, down: bool = False) -> None:
        """Configure the faults: share of calls that time out, and whether keys deduplicate."""
        self._rng = random.Random(seed)
        self.timeout_rate = timeout_rate
        self.processed_on_timeout = processed_on_timeout
        self.idempotent = idempotent
        self.down = down
        self._ids = itertools.count(1)
        self._lock = threading.Lock()
        self.records: list[dict] = []
        self.by_key: dict[str, dict] = {}
        self.calls: Tally = Tally()
        self._forced: list[bool] = []

    def fail_next(self, n: int = 1, processed: bool = True) -> None:
        """Make the next ``n`` calls time out; ``processed`` says whether the money moved anyway."""
        with self._lock:
            self._forced += [processed] * n

    def _call(self, op: str, key: str, ref: str, amount_cents: int, card: str | None) -> dict:
        with self._lock:
            self.calls[op] += 1
            if self.down:
                self.calls[f"{op}_unavailable"] += 1
                raise PaymentUnavailable("payment gateway unavailable")
            if self.idempotent and key in self.by_key:
                self.calls[f"{op}_replayed"] += 1
                return dict(self.by_key[key], replayed=True)
            if card is not None and card in DECLINED_CARDS:
                self.calls[f"{op}_declined"] += 1
                raise Declined(f"card {card} declined")
            if self._forced:
                timed_out, processed = True, self._forced.pop(0)
            else:
                timed_out = self.timeout_rate > 0 and self._rng.random() < self.timeout_rate
                processed = not timed_out or self._rng.random() < self.processed_on_timeout
            record = None
            if processed:
                record = {"id": f"ch_{next(self._ids):07d}", "op": op, "key": key, "ref": ref,
                          "amount_cents": amount_cents, "card": card, "replayed": False}
                self.records.append(record)
                self.by_key.setdefault(key, record)
            if timed_out:
                self.calls[f"{op}_timeout"] += 1
                raise PaymentTimeout(f"{op} {key} timed out")
            self.calls[f"{op}_ok"] += 1
            return dict(record)

    def charge(self, key: str, ref: str, amount_cents: int, card: str) -> dict:
        """Take ``amount_cents`` from ``card`` (pay now, a fee, a price difference)."""
        return self._call("charge", key, ref, amount_cents, card)

    def guarantee(self, key: str, ref: str, card: str) -> dict:
        """Verify and keep the card on file for pay at the hotel (amount 0)."""
        return self._call("guarantee", key, ref, 0, card)

    def refund(self, key: str, ref: str, amount_cents: int) -> dict:
        """Give money back."""
        return self._call("refund", key, ref, amount_cents, None)

    def charge_guaranteed(self, key: str, ref: str, guarantee_key: str, amount_cents: int) -> dict:
        """Charge the card kept by a guarantee (a late cancellation fee on a pay-at-hotel booking)."""
        with self._lock:
            g = self.by_key.get(guarantee_key)
        if g is None:
            raise Declined(f"no card on file for {guarantee_key}")
        return self._call("charge", key, ref, amount_cents, g["card"])

    def lookup(self, key: str) -> dict | None:
        """Status query: the record made with this key, if any (what a client asks after a timeout).

        Raises :class:`PaymentUnavailable` while the gateway is down: then nobody knows yet.
        """
        with self._lock:
            if self.down:
                raise PaymentUnavailable("payment gateway unavailable")
            r = self.by_key.get(key)
            return dict(r) if r else None

    def net_for(self, ref: str) -> int:
        """Charges minus refunds for one reservation, in cents."""
        with self._lock:
            return sum(r["amount_cents"] if r["op"] == "charge" else -r["amount_cents"] if r["op"] == "refund" else 0
                       for r in self.records if r["ref"] == ref)

    def double_charges(self) -> int:
        """Reservations charged more than once under the *same* key (the bug a blind retry causes)."""
        with self._lock:
            per_key = Tally(r["key"] for r in self.records if r["op"] == "charge")
        return sum(1 for n in per_key.values() if n > 1)
