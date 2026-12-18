"""Injected time, so holds, expiry, replication lag and the simulations are reproducible.

A booking system is full of time: a hold expires after ten minutes, a
cancellation is free until three days before check-in, an availability
event reaches the search cache two seconds after the commit, a replica is
half a second behind the primary. Reading the wall clock inside that code
would make every test depend on how fast the machine is, so the clock is
passed in. Times are **seconds** (floats).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import threading
import time
from typing import Protocol


class Clock(Protocol):
    """Anything with a ``now()`` that returns seconds."""

    def now(self) -> float:
        """Return the current time in seconds."""
        ...


class SystemClock:
    """Monotonic wall-clock seconds, used by the live HTTP service of ``make run``."""

    def __init__(self) -> None:
        """Start counting from zero so logs and decisions show small numbers."""
        self._origin = time.monotonic()

    def now(self) -> float:
        """Seconds since this clock was created."""
        return time.monotonic() - self._origin


class FakeClock:
    """A clock that only moves when a test or the simulation tells it to. Thread-safe."""

    def __init__(self, start: float = 0.0) -> None:
        """Start the clock at ``start`` seconds."""
        self._now = float(start)
        self._lock = threading.Lock()

    def now(self) -> float:
        """Return the current fake time."""
        with self._lock:
            return self._now

    def advance(self, seconds: float) -> None:
        """Move time forward; going backwards is refused (a cooldown would restart)."""
        if seconds < 0:
            raise ValueError("the clock cannot go backwards")
        with self._lock:
            self._now += seconds

    def set(self, t: float) -> None:
        """Jump to ``t`` (used by the event loop of the simulation); never backwards."""
        with self._lock:
            if t < self._now:
                raise ValueError("the clock cannot go backwards")
            self._now = float(t)
