"""Injected time, so uploads, retries, fan-out, stories and the simulation are reproducible.

A photo app is full of timers: a pre-signed upload URL expires after 15
minutes, a processing job becomes visible again 30 s after a worker took it,
a retry waits a jittered backoff, like counters are aggregated every 5 s, a
story disappears after 24 hours and a feed session lives for 15 minutes.
Reading the wall clock inside that code would make every test depend on the
machine, so the clock is passed in. Times are integer milliseconds.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import threading
import time
from typing import Protocol


class Clock(Protocol):
    """Anything with a ``now_ms()`` that returns milliseconds."""

    def now_ms(self) -> int:
        """Return the current time in milliseconds."""
        ...


class SystemClock:
    """The real wall clock, used by the HTTP server of ``make run``."""

    def now_ms(self) -> int:
        """Return the current wall-clock time in whole milliseconds."""
        return time.time_ns() // 1_000_000


class FakeClock:
    """A clock that only moves when a test or the simulation tells it to. Thread-safe.

    ``set_back`` exists only to show what the ID generator does when the
    system clock steps backwards (an NTP correction); nothing else uses it.
    """

    def __init__(self, start_ms: int = 0) -> None:
        """Start the clock at ``start_ms``."""
        self._now = int(start_ms)
        self._lock = threading.Lock()

    def now_ms(self) -> int:
        """Return the current fake time."""
        with self._lock:
            return self._now

    def advance(self, ms: int) -> None:
        """Move time forward by ``ms``."""
        if ms < 0:
            raise ValueError("use set_back to move the clock backwards on purpose")
        with self._lock:
            self._now += int(ms)

    def set(self, ms: int) -> None:
        """Jump forward to ``ms`` (the event loop of the simulation)."""
        with self._lock:
            if ms < self._now:
                raise ValueError("the clock cannot go backwards")
            self._now = int(ms)

    def set_back(self, ms: int) -> None:
        """Step the clock backwards by ``ms`` (an NTP correction), for the ID generator test."""
        with self._lock:
            self._now -= int(ms)
