"""Small test doubles shared by several suites.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations


class FakeClock:
    """A millisecond clock that only moves when a test says so.

    Pass the instance wherever a ``clock: Callable[[], int]`` is expected.
    """

    def __init__(self, start_ms: int = 0) -> None:
        """Start at ``start_ms``."""
        self.now = start_ms

    def __call__(self) -> int:
        """Return the current fake time."""
        return self.now

    def advance(self, delta_ms: int) -> None:
        """Move time forward by ``delta_ms``."""
        self.now += delta_ms
