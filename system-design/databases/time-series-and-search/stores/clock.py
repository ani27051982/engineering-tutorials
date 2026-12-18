"""Injected time, so refresh intervals, block cuts, retention and the simulation are reproducible.

Both stores in this lesson are full of time: a time-series head cuts a block
every 2 hours and accepts out-of-order samples only inside a window, rollups
close a minute or an hour after the fact, retention drops old blocks, and a
search shard makes new documents searchable only at its next refresh.
Reading the wall clock inside that code would make every test depend on how
fast the machine is, so the clock is passed in. Times are milliseconds;
:class:`FakeClock` may also be *set* to a fractional time by the
virtual-clock simulation.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import threading
import time
from typing import Protocol


class Clock(Protocol):
    """Anything with ``now_ms()`` (milliseconds) and ``sleep(ms)``."""

    def now_ms(self) -> float:
        """Return the current time in milliseconds."""
        ...

    def sleep(self, ms: float) -> None:
        """Wait ``ms`` milliseconds."""
        ...


class SystemClock:
    """The real wall clock, used by the HTTP server of ``make run``."""

    def now_ms(self) -> float:
        """Return the current wall-clock time in whole milliseconds."""
        return time.time_ns() // 1_000_000

    def sleep(self, ms: float) -> None:
        """Wait ``ms`` of real time (used by ``refresh=wait_for``)."""
        if ms > 0:
            time.sleep(ms / 1000)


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
        """Move time forward by ``ms``; going backwards is refused (a refresh would run twice)."""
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

    def sleep(self, ms: float) -> None:
        """A wait on a fake clock simply moves it forward."""
        self.advance(max(0.0, ms))
