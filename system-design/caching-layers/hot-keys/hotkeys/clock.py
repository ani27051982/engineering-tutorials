"""Injected time, so detection windows, TTLs and the simulation are reproducible.

Hot-key handling is full of time: a detector counts requests in a sliding
window, a near cache keeps an entry for a short TTL, a replica applies writes
some milliseconds late, a sharded counter is aggregated every few hundred
milliseconds and a cache shard has a queue measured in milliseconds of work.
Reading the wall clock inside that code would make every test depend on how
fast the machine is. So the clock is passed in. Times are milliseconds;
:class:`FakeClock` may also be *set* to a fractional time by the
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
    """Real time for the HTTP server of ``make run``: the wall clock at start, then the monotonic clock.

    Node queues, in-flight fetches and TTLs all compare a stored time with
    "now". The plain wall clock can be set back (time synchronisation); every
    stored time would then lie in the future, the nodes would shed reads and
    finished fetches would be joined again for as long as the step was. The
    monotonic clock never goes back, so only the starting point is wall time.
    """

    def __init__(self) -> None:
        """Remember how far the wall clock is ahead of the monotonic clock."""
        self._offset_ns = time.time_ns() - time.monotonic_ns()

    def now_ms(self) -> float:
        """Milliseconds since the epoch, never going back."""
        return (self._offset_ns + time.monotonic_ns()) // 1_000_000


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
