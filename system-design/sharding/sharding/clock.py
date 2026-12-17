"""Injectable clocks: real time for the HTTP service, virtual time for tests.

Every component that waits or measures time takes a clock instead of calling
``time.monotonic()`` or ``time.sleep()`` directly. Tests and the load-test
simulation pass a :class:`VirtualClock`, so a "30 ms backoff" or a "2 second
run" costs no real time and gives the same numbers on every machine.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import time


class SystemClock:
    """Wall-clock time (monotonic), used by the HTTP service."""

    def now(self) -> float:
        """Seconds from an arbitrary fixed point; only differences matter."""
        return time.monotonic()

    def sleep(self, seconds: float) -> None:
        """Block the calling thread for ``seconds``."""
        if seconds > 0:
            time.sleep(seconds)


class VirtualClock:
    """A clock that only moves when told to. ``sleep`` advances it instantly."""

    def __init__(self, start: float = 0.0) -> None:
        """Start at ``start`` seconds."""
        self._now = start

    def now(self) -> float:
        """Current virtual time in seconds."""
        return self._now

    def advance(self, seconds: float) -> None:
        """Move time forward (never backwards)."""
        if seconds < 0:
            raise ValueError("time cannot go backwards")
        self._now += seconds

    def set(self, when: float) -> None:
        """Jump to ``when`` (used by the discrete-event simulation)."""
        if when < self._now:
            raise ValueError("time cannot go backwards")
        self._now = when

    def sleep(self, seconds: float) -> None:
        """Advance time by ``seconds`` without blocking."""
        self.advance(max(0.0, seconds))
