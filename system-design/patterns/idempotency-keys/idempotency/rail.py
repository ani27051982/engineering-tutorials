"""A fake external payment rail (the "foreign state" a transfer changes).

The rail is the part of a transfer that the local database cannot roll back:
once the rail has moved money, a crash on our side does not undo it. That is
why the call sits in its own phase between two local transactions, and why
the call carries its own idempotency key downstream: the transfer id. If the
process dies after the rail moved the money but before the result was
recorded, the recovery worker calls the rail again with the *same* transfer
id and the rail answers with the first result instead of moving the money a
second time.

``ExternalRail(dedupe=False)`` is a rail without that downstream key; the
crash-recovery example shows it paying twice after exactly that crash.

Failure injection: ``fail_next(n)`` makes the next ``n`` calls raise
:class:`RailUnavailable` before anything happens (a transient outage),
``gate`` (a :class:`threading.Event`) holds calls until it is set (a slow
dependency, used to create concurrent duplicates in tests), and destinations
that start with ``blocked-`` are declined (a definitive answer).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import threading
import time
from dataclasses import dataclass


class RailUnavailable(Exception):
    """A transient failure: no answer to rely on, call again later with the same transfer id.

    A client for a real rail must set a timeout on its call and raise this
    when it runs out. The money may have moved by then, and that is safe only
    because the next call carries the same transfer id and the rail dedupes
    by it. :class:`~idempotency.service.TransferService` sets no timeout of
    its own: it waits as long as :meth:`ExternalRail.send` does.
    """


@dataclass(frozen=True)
class RailResult:
    """The rail's answer for one transfer id."""

    ref: str
    accepted: bool
    reason: str | None = None

    def as_tuple(self) -> tuple:
        """Compact form stored in the key record."""
        return (self.ref, self.accepted, self.reason)


class ExternalRail:
    """Moves money to external destinations; dedupes by transfer id unless told not to."""

    def __init__(self, dedupe: bool = True, latency_s: float = 0.0) -> None:
        """``latency_s`` is a real sleep per call (only the HTTP load test uses it)."""
        self.dedupe = dedupe
        self.latency_s = latency_s
        self.results: dict[str, RailResult] = {}
        self.movements: list[tuple[str, str, int]] = []  # (transfer_id, to, amount) per real payout
        self.calls = 0
        self.deduped = 0
        self.unavailable_calls = 0
        self._fail_next = 0
        self._seq = 0
        self.gate: threading.Event | None = None
        self._lock = threading.Lock()

    def fail_next(self, n: int = 1) -> None:
        """Make the next ``n`` calls fail with :class:`RailUnavailable`."""
        with self._lock:
            self._fail_next += n

    def send(self, transfer_id: str, to: str, amount: int, currency: str) -> RailResult:
        """Pay ``amount`` to ``to`` once per ``transfer_id`` (when ``dedupe`` is on)."""
        with self._lock:
            self.calls += 1
            if self._fail_next:
                self._fail_next -= 1
                self.unavailable_calls += 1
                raise RailUnavailable("rail unavailable")
        gate = self.gate
        if gate is not None:
            gate.wait(10)
        if self.latency_s:
            time.sleep(self.latency_s)
        with self._lock:
            if self.dedupe and transfer_id in self.results:
                self.deduped += 1
                return self.results[transfer_id]
            self._seq += 1
            n = self._seq
            if to.startswith("blocked-"):
                result = RailResult(f"rail_{n:07d}", False, "destination_blocked")
            else:
                result = RailResult(f"rail_{n:07d}", True)
                self.movements.append((transfer_id, to, amount))
            self.results[transfer_id] = result
            return result

    def movements_for(self, transfer_id: str) -> int:
        """How many times money really moved for one transfer id."""
        with self._lock:
            return sum(1 for t, _, _ in self.movements if t == transfer_id)
