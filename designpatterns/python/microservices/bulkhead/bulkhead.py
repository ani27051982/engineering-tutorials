"""Bulkhead: isolate each dependency in its own pool of concurrent calls.

A ship's bulkheads split the hull into compartments so one leak cannot sink
the whole ship. Here every downstream dependency gets its own compartment::

    acquire(id) --slot free--------------------> ACTIVE   (runs now)
                --all slots busy, queue has room-> QUEUED   (FIFO, waits)
                --all slots busy, queue full----> REJECTED (fail fast, counted)
    release(id) --queue not empty--> the OLDEST queued call becomes ACTIVE

Because each :class:`Bulkhead` has its own slots, a slow ``payments``
dependency that holds all of its slots cannot take any of ``catalog``'s: the
:class:`BulkheadRegistry` keeps one bulkhead per downstream name.

``acquire``/``release`` model calls that span time (start now, finish later),
which is how the queue becomes visible in a deterministic, single-threaded
lesson. :meth:`Bulkhead.execute` is the wrapper for an ordinary synchronous
call: a caller that cannot wait is rejected instead of queued. Behaviour
matches ``fixtures/regression/bulkhead.json``.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import itertools
import threading
from collections import deque
from collections.abc import Callable
from enum import StrEnum
from typing import TypeVar

T = TypeVar("T")


class Admission(StrEnum):
    """What :meth:`Bulkhead.acquire` did with a call (values match the fixtures)."""

    ACTIVE = "active"
    QUEUED = "queued"
    REJECTED = "rejected"


class BulkheadFullError(Exception):
    """Raised by :meth:`Bulkhead.execute` when no slot is free.

    ``http_status = 503`` lets a gateway answer "Service Unavailable" without
    importing this module, like ``CircuitOpenError``.
    """

    http_status = 503

    def __init__(self, name: str) -> None:
        """Remember which bulkhead was full."""
        super().__init__(f"bulkhead {name!r} is full")
        self.bulkhead = name


class Bulkhead:
    """``max_concurrent`` slots plus a FIFO queue of at most ``max_queue`` waiting calls.

    Invariant: the queue is only non-empty while every slot is taken, so a
    new call can never overtake one that is already waiting. All state
    changes happen under one lock, so the counters stay consistent if several
    threads share a bulkhead.
    """

    def __init__(self, name: str, max_concurrent: int, max_queue: int) -> None:
        """Create an empty bulkhead.

        Raises:
            ValueError: if ``max_concurrent < 1`` or ``max_queue < 0``.
        """
        if max_concurrent < 1 or max_queue < 0:
            raise ValueError("max_concurrent must be >= 1 and max_queue >= 0")
        self.name = name
        self.max_concurrent = max_concurrent
        self.max_queue = max_queue
        self._active: set[str] = set()
        self._queue: deque[str] = deque()
        self._rejected = 0
        self._lock = threading.Lock()
        # execute() needs ids of its own; the NUL prefix cannot clash with
        # any id a caller would reasonably choose.
        self._ids = (f"\0execute-{n}" for n in itertools.count(1))

    @property
    def active_count(self) -> int:
        """Calls holding a slot right now."""
        return len(self._active)

    @property
    def queued_count(self) -> int:
        """Calls waiting for a slot."""
        return len(self._queue)

    @property
    def rejected_count(self) -> int:
        """Calls turned away since the bulkhead was created."""
        return self._rejected

    @property
    def is_saturated(self) -> bool:
        """True when every slot is taken (a health check reports this)."""
        return len(self._active) == self.max_concurrent

    def acquire(self, call_id: str) -> Admission:
        """Admit, queue or reject the call ``call_id``.

        Raises:
            ValueError: if ``call_id`` is already active or queued.
        """
        with self._lock:
            if call_id in self._active or call_id in self._queue:
                raise ValueError(f"call {call_id!r} is already in bulkhead {self.name!r}")
            if len(self._active) < self.max_concurrent:
                self._active.add(call_id)
                return Admission.ACTIVE
            if len(self._queue) < self.max_queue:
                self._queue.append(call_id)
                return Admission.QUEUED
            self._rejected += 1
            return Admission.REJECTED

    def release(self, call_id: str) -> str | None:
        """Free the slot of active call ``call_id``.

        Returns:
            The id of the oldest queued call, which now holds the slot, or
            ``None`` when nobody was waiting.

        Raises:
            ValueError: if ``call_id`` is not active (unknown, or only queued).
        """
        with self._lock:
            if call_id not in self._active:
                raise ValueError(f"call {call_id!r} is not active in bulkhead {self.name!r}")
            self._active.remove(call_id)
            if not self._queue:
                return None
            # Hand the slot over directly instead of letting callers race for
            # it: FIFO is what makes the queue fair.
            promoted = self._queue.popleft()
            self._active.add(promoted)
            return promoted

    def execute(self, operation: Callable[[], T]) -> T:
        """Run ``operation`` in a free slot and release the slot afterwards.

        A synchronous caller cannot wait in the queue, so when no slot is free
        the call is rejected at once.

        Raises:
            BulkheadFullError: no free slot (``operation`` is not run).
            Exception: whatever ``operation`` raised; the slot is still released.
        """
        with self._lock:
            # A free slot implies an empty queue (see the class invariant), so
            # taking it here never overtakes a waiting call.
            if len(self._active) >= self.max_concurrent:
                self._rejected += 1
                raise BulkheadFullError(self.name)
            call_id = next(self._ids)
            self._active.add(call_id)
        try:
            return operation()
        finally:
            self.release(call_id)


class BulkheadRegistry:
    """One :class:`Bulkhead` per downstream dependency, looked up by name."""

    def __init__(self) -> None:
        """Start with no bulkheads."""
        self._bulkheads: dict[str, Bulkhead] = {}

    def register(self, name: str, max_concurrent: int, max_queue: int) -> Bulkhead:
        """Create and return the bulkhead for ``name``.

        Raises:
            ValueError: if ``name`` is already registered or the limits are invalid.
        """
        if name in self._bulkheads:
            raise ValueError(f"bulkhead {name!r} already registered")
        bulkhead = Bulkhead(name, max_concurrent, max_queue)
        self._bulkheads[name] = bulkhead
        return bulkhead

    def get(self, name: str) -> Bulkhead:
        """Return the bulkhead for ``name``.

        Raises:
            KeyError: if ``name`` was never registered.
        """
        try:
            return self._bulkheads[name]
        except KeyError:
            raise KeyError(f"no bulkhead named {name!r}") from None

    def names(self) -> list[str]:
        """All registered names, sorted."""
        return sorted(self._bulkheads)


def main() -> None:
    """Demo: per-dependency pools: admit, queue, reject, hand a slot to the oldest waiter.

    Run from ``designpatterns/python``::

        python3 -m microservices.bulkhead.bulkhead
    """
    print("== Bulkhead ==")
    registry = BulkheadRegistry()
    payments = registry.register("payments", max_concurrent=2, max_queue=1)
    registry.register("search", max_concurrent=5, max_queue=0)
    print(f"registry names -> {registry.names()}")
    for call_id in ("c1", "c2", "c3", "c4"):
        print(f"payments.acquire({call_id!r}) -> {payments.acquire(call_id)}")
    print(f"active {payments.active_count}, queued {payments.queued_count}, rejected {payments.rejected_count}, "
          f"saturated {payments.is_saturated}")
    # Releasing a slot hands it straight to the oldest queued call (FIFO, no race).
    print(f"payments.release('c1') -> promoted {payments.release('c1')}")
    # Slow payments cannot starve search: it has its own pool.
    print(f"search.execute(...) while payments is full -> {registry.get('search').execute(lambda: 'results')}")
    try:
        payments.execute(lambda: "charge")
    except BulkheadFullError as exc:
        print(f"payments.execute(...) while full -> error: {exc} (HTTP {exc.http_status})")
    try:
        payments.release("c4")
    except ValueError as exc:
        print(f"release('c4') (rejected earlier) -> error: {exc}")


if __name__ == "__main__":
    main()
