"""Clocks that can be injected into time-dependent caches.

Anything that expires needs "now". Reading ``time.monotonic()`` directly makes
tests slow (they must sleep) and flaky (they race the scheduler). Passing a
clock object in instead lets production use the real time and tests move time
forward by exactly the amount they want.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import threading
import time
from typing import Protocol


class Clock(Protocol):
    """Anything with a ``now()`` that returns seconds as a float."""

    def now(self) -> float:
        """Return the current time in seconds. Only differences are meaningful."""
        ...


class SystemClock:
    """The real clock.

    ``time.monotonic`` is used rather than ``time.time`` because wall-clock
    time can jump backwards (NTP corrections, daylight saving changes on badly
    configured hosts), which would make entries live forever or die early.
    """

    def now(self) -> float:
        """Return monotonic seconds since an arbitrary point."""
        return time.monotonic()


class FakeClock:
    """A clock that only moves when a test tells it to.

    Thread-safe so the stampede tests can share one instance across threads.
    """

    def __init__(self, start: float = 0.0) -> None:
        """Start the clock at ``start`` seconds."""
        self._now = start
        self._lock = threading.Lock()

    def now(self) -> float:
        """Return the current fake time."""
        with self._lock:
            return self._now

    def advance(self, seconds: float) -> None:
        """Move time forward. Moving backwards is refused, like a monotonic clock."""
        if seconds < 0:
            raise ValueError("a monotonic clock cannot go backwards")
        with self._lock:
            self._now += seconds
