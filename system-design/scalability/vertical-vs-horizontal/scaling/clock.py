"""Injected time, so replica lag, cache TTLs and the simulations are reproducible.

Replica lag ("a write is visible on the replica 50 ms later"), cache TTLs and
health-check timeouts are all about time. Reading the wall clock inside that
code would make every test depend on how fast the machine is, so the clock is
passed in. Times are milliseconds; :class:`FakeClock` may also be *set* to a
fractional time by the virtual-clock simulation.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import threading
import time
from typing import Protocol


class Clock(Protocol):
    """Anything with a ``now_ms()`` that returns milliseconds."""

    def now_ms(self) -> float:
        """Return the current time in milliseconds."""
        ...


class SystemClock:
    """The machine's monotonic clock, used by the HTTP server of ``make run``.

    Not the wall clock: that one can be set back (an NTP step), and then the
    log times of the store would be out of order and cache entries would
    outlive their TTL. Nothing here needs a calendar date.
    """

    def now_ms(self) -> float:
        """Return the milliseconds since some fixed point in the past; never goes back."""
        return time.monotonic_ns() / 1_000_000


class FakeClock:
    """A clock that only moves when a test or the simulation tells it to. Thread-safe."""

    def __init__(self, start_ms: float = 0) -> None:
        """Start the clock at ``start_ms``."""
        self._now = start_ms
        self._lock = threading.Lock()

    def now_ms(self) -> float:
        """Return the current fake time."""
        with self._lock:
            return self._now

    def advance(self, ms: float) -> None:
        """Move time forward by ``ms``; going backwards is refused (replica lag would run backwards)."""
        if ms < 0:
            raise ValueError("the clock cannot go backwards")
        with self._lock:
            self._now += ms

    def set(self, ms: float) -> None:
        """Jump to ``ms`` (used by the event loop of the simulation); never backwards."""
        with self._lock:
            if ms < self._now:
                raise ValueError("the clock cannot go backwards")
            self._now = ms
