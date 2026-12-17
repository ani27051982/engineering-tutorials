"""Injected time.

Time decay ("a search from last week counts less than one from today") needs
"now". Reading the system clock inside the aggregator would make every test
depend on the day it runs; an injected clock lets a test replay a week of
query logs and ask for the scores "as of" any moment. Times are integer
milliseconds since the Unix epoch (UTC).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import threading
import time
from typing import Protocol


class Clock(Protocol):
    """Anything with a ``now_ms()`` returning integer milliseconds since the epoch."""

    def now_ms(self) -> int:
        """Return the current time in milliseconds (UTC)."""
        ...


class SystemClock:
    """The real wall clock (query logs are stamped with wall time, not ``monotonic``)."""

    def now_ms(self) -> int:
        """Return the current wall-clock time in milliseconds."""
        return time.time_ns() // 1_000_000


class FakeClock:
    """A clock that only moves when a test tells it to. Thread-safe."""

    def __init__(self, start_ms: int = 0) -> None:
        """Start at ``start_ms``."""
        self._now = start_ms
        self._lock = threading.Lock()

    def now_ms(self) -> int:
        """Return the current fake time."""
        with self._lock:
            return self._now

    def advance(self, ms: int) -> None:
        """Move forward by ``ms``; going backwards is refused."""
        if ms < 0:
            raise ValueError("the clock cannot go backwards")
        with self._lock:
            self._now += ms


class ShiftedClock:
    """Real elapsed time, starting from a chosen moment (the demo server starts "at the end of the log")."""

    def __init__(self, start_ms: int) -> None:
        """``now_ms()`` is ``start_ms`` now and moves forward with the monotonic clock."""
        self._start = start_ms
        self._t0 = time.monotonic_ns()

    def now_ms(self) -> int:
        """``start_ms`` plus the real milliseconds elapsed since construction."""
        return self._start + (time.monotonic_ns() - self._t0) // 1_000_000
