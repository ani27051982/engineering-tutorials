"""Injected time, so TTLs, fsync batches, elections and the simulation are reproducible.

A broker is full of time: a message or a queue TTL says when a message
expires, the message store flushes to disk in batches, a quorum queue elects
a new leader after a timeout, and rates on ``/metrics`` are messages per
second. Reading the wall clock inside that code would make every test depend
on how fast the machine is, so the clock is passed in. Times are
milliseconds; :class:`FakeClock` may be *set* to a fractional time by the
virtual-clock simulation.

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
    """Real time, used by the HTTP server of ``make run``.

    It reads the wall clock once and then counts with the monotonic clock,
    because the wall clock can be set back (NTP, an operator): fsync batches
    would stop and TTLs would grow until it had caught up.
    """

    def __init__(self) -> None:
        """Start at the current wall-clock time."""
        self._offset_ns = time.time_ns() - time.monotonic_ns()

    def now_ms(self) -> float:
        """Return the current time in milliseconds; it never goes backwards."""
        return (self._offset_ns + time.monotonic_ns()) / 1_000_000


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
        """Move time forward by ``ms``; going backwards is refused (a TTL would revive)."""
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
