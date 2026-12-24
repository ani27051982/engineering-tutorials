"""Injected time, so ages, lags and reports are the same on every run.

The checker is mostly about time: how old is this write, when is the next look
due, how far behind am I. Reading the wall clock inside that code would make a
10 minute test take 10 minutes. So the clock is passed in. Times are in
milliseconds.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import threading
import time


class SystemClock:
    """The real clock, used by the HTTP server of ``make run``."""

    def now_ms(self) -> float:
        """Return the current time in whole milliseconds."""
        return time.time_ns() // 1_000_000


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

    def set(self, ms: float) -> None:
        """Jump to ``ms``; going backwards is refused (a write would get a negative age)."""
        with self._lock:
            if ms < self._now:
                raise ValueError("the clock cannot go backwards")
            self._now = ms

    def advance(self, ms: float) -> None:
        """Move time forward by ``ms``."""
        self.set(self.now_ms() + ms)
