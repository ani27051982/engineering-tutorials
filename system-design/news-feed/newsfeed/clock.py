"""Injected time and IDs, so every feed is reproducible in tests.

A news feed is ordered by time, so reading the wall clock inside the code
would make every test depend on when it runs (and on how fast the machine
is). Instead the clock is passed in. Times are integer milliseconds, like the
rest of this repository, so no float rounding ever changes an order.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import itertools
import threading
import time
from typing import Protocol


class Clock(Protocol):
    """Anything with a ``now_ms()`` that returns integer milliseconds."""

    def now_ms(self) -> int:
        """Return the current time in milliseconds since the Unix epoch."""
        ...


class SystemClock:
    """The real wall clock, used by the demo server.

    Wall time (not ``time.monotonic``) because post timestamps are shown to
    people and compared across machines. Wall time can step back (an NTP
    correction), and posts must be stored in time order, so this clock then
    stands still until the wall clock has caught up; post IDs keep the order
    of posts stamped in the same millisecond. Thread-safe.
    """

    def __init__(self) -> None:
        """Start at the wall clock's current time."""
        self._last = 0
        self._lock = threading.Lock()

    def now_ms(self) -> int:
        """Return the wall-clock time in milliseconds, never less than the call before."""
        with self._lock:
            self._last = max(self._last, time.time_ns() // 1_000_000)
            return self._last


class FakeClock:
    """A clock that only moves when a test tells it to. Thread-safe."""

    def __init__(self, start_ms: int = 0) -> None:
        """Start the clock at ``start_ms``."""
        self._now = start_ms
        self._lock = threading.Lock()

    def now_ms(self) -> int:
        """Return the current fake time."""
        with self._lock:
            return self._now

    def advance(self, ms: int) -> None:
        """Move time forward by ``ms``; going backwards is refused (posts would reorder)."""
        if ms < 0:
            raise ValueError("the clock cannot go backwards")
        with self._lock:
            self._now += ms


class SequentialIds:
    """Increasing integer IDs: 1, 2, 3, ...

    Production systems use Snowflake-style IDs (a timestamp in the high bits),
    which have the property this lesson relies on: a later post never gets a
    smaller ID, so ``post_id`` breaks ties between posts made in the same
    millisecond in publish order.
    """

    def __init__(self, start: int = 1) -> None:
        """First ID returned is ``start``."""
        self._counter = itertools.count(start)
        self._lock = threading.Lock()

    def next_id(self) -> int:
        """Return the next ID."""
        with self._lock:
            return next(self._counter)
