"""Injected time and IDs.

Quiet hours, rate limits, retry back-off and idempotency windows all depend on
"now". Reading the system clock inside them would force tests to sleep for
hours of simulated time; an injected clock lets a test jump to 06:59 and then
to 07:00 instantly. Times are integer milliseconds since the Unix epoch (UTC).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import itertools
import threading
import time
from typing import Protocol


class Clock(Protocol):
    """Anything with a ``now_ms()`` returning integer milliseconds since the epoch."""

    def now_ms(self) -> int:
        """Return the current time in milliseconds (UTC)."""
        ...


class SystemClock:
    """The real wall clock (quiet hours are a wall-clock idea, so not ``monotonic``)."""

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

    def set(self, ms: int) -> None:
        """Jump forward to ``ms`` (convenient for "it is now 07:00")."""
        self.advance(ms - self.now_ms())


class SequentialIds:
    """IDs like ``n1``, ``n2``, ... with a prefix per kind of object."""

    def __init__(self, prefix: str) -> None:
        """IDs start with ``prefix``."""
        self.prefix = prefix
        self._counter = itertools.count(1)
        self._lock = threading.Lock()

    def next_id(self) -> str:
        """Return the next ID."""
        with self._lock:
            return f"{self.prefix}{next(self._counter)}"
