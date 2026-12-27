"""A stand-in for the external legacy payment switch (it is not ours, and we cannot change it).

Everything about it is foreign to the domain, which is why the core never
talks to it directly:

* **Text protocol.** ``PAY|<ref>|<BENEFICIARY>|<amount>|<CCY>`` and
  ``STAT|<ref>``; answers are ``<code>|<detail>``.
* **Major units.** ``12.34`` for 1,234 cents (``1500`` for 1,500 yen).
  References are at most 12 characters, beneficiaries upper case.
* **Numeric response codes.** ``00`` approved, ``05``/``14``/``51``
  declined, ``13`` bad amount, ``25`` unknown reference (for STAT),
  ``91``/``96`` switch down or broken.
* **No idempotency.** Sending the same reference twice pays twice. Only
  ``STAT`` lets a caller find out whether an earlier try went through.
* **Bad days.** ``down`` answers 91 at once; ``hang_ms`` makes every call
  take that long without processing it (a stuck switch); ``slow_prob`` of
  calls take ``slow_ms`` but *are* processed, so a caller that times out
  does not know the payment happened.

Time passes through an injected ``sleep_ms`` (a fake clock in tests and the
simulation, a real sleep in ``make run``), and randomness through a seed.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import random
import re
import threading
from collections.abc import Callable

_AMOUNT_2 = re.compile(r"^\d+\.\d{2}$")
_AMOUNT_0 = re.compile(r"^\d+$")
_BENEFICIARY = re.compile(r"^[A-Z0-9-]{1,20}$")


class LegacyTimeout(Exception):
    """The caller's timeout elapsed before the switch answered (it may still have processed the request)."""


class LegacySwitch:
    """The fake legacy payment switch."""

    def __init__(self, sleep_ms: Callable[[float], None], base_ms: float = 40.0, tail_ms: float = 20.0,
                 slow_prob: float = 0.0, slow_ms: float = 3_000.0, seed: int = 7) -> None:
        """Latency is ``base_ms`` plus an exponential tail of mean ``tail_ms``.

        ``slow_prob`` of calls take ``slow_ms`` instead.
        """
        self.sleep_ms = sleep_ms
        self.base_ms, self.tail_ms = base_ms, tail_ms
        self.slow_prob, self.slow_ms = slow_prob, slow_ms
        self.rng = random.Random(seed)
        self.down = False
        self.hang_ms: float | None = None
        self.declined_beneficiaries: set[str] = set()
        self.payments: list[tuple[str, str, str, str, str]] = []  # (txn, ref, beneficiary, amount, ccy)
        self.by_ref: dict[str, str] = {}  # ref -> "00|TXN..." or a decline answer
        self.calls = {"PAY": 0, "STAT": 0}
        self._lock = threading.Lock()
        self._txn = 0

    def latency(self) -> float:
        """One call's latency in ms (seeded)."""
        with self._lock:
            if self.slow_prob and self.rng.random() < self.slow_prob:
                return self.slow_ms
            return self.base_ms + (self.rng.expovariate(1 / self.tail_ms) if self.tail_ms else 0.0)

    def call(self, request: str, timeout_ms: float) -> str:
        """Send one request line; returns the answer line or raises :class:`LegacyTimeout`."""
        verb = request.split("|", 1)[0]
        with self._lock:
            self.calls[verb] = self.calls.get(verb, 0) + 1
        hang_ms = self.hang_ms  # read once: the switch may recover while this call still waits
        if hang_ms is not None:  # stuck: nothing is processed, nothing comes back in time
            self.sleep_ms(min(hang_ms, timeout_ms))
            if hang_ms > timeout_ms:
                raise LegacyTimeout(request)
            return "96|SYSTEM MALFUNCTION"
        took = self.latency()
        answer = "91|ISSUER OR SWITCH INOPERATIVE" if self.down else self._process(request)
        if took > timeout_ms:
            self.sleep_ms(timeout_ms)
            raise LegacyTimeout(request)
        self.sleep_ms(took)
        return answer

    def _process(self, request: str) -> str:
        parts = request.split("|")
        with self._lock:
            if parts[0] == "STAT" and len(parts) == 2:
                return self.by_ref.get(parts[1], "25|UNABLE TO LOCATE RECORD")
            if parts[0] != "PAY" or len(parts) != 5:
                return "30|FORMAT ERROR"
            _, ref, beneficiary, amount, ccy = parts
            pattern = _AMOUNT_0 if ccy == "JPY" else _AMOUNT_2
            if len(ref) > 12 or not pattern.match(amount):
                return "13|INVALID AMOUNT"
            if not _BENEFICIARY.match(beneficiary):
                return "14|INVALID ACCOUNT"
            if beneficiary in self.declined_beneficiaries:
                answer = "05|DO NOT HONOUR"
            else:
                self._txn += 1
                txn = f"TXN{self._txn:07d}"
                self.payments.append((txn, ref, beneficiary, amount, ccy))
                answer = f"00|{txn}"
            self.by_ref[ref] = answer
            return answer

    def paid_refs(self) -> list[str]:
        """References paid, once per payment (a reference paid twice appears twice)."""
        with self._lock:
            return [p[1] for p in self.payments]
