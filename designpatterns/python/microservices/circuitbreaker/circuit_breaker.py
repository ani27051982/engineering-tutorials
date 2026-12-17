"""Circuit Breaker: stop calling a failing dependency for a while.

States::

    CLOSED --(failure_threshold consecutive failures)--> OPEN
    OPEN   --(reset_timeout_ms elapsed, on the next call)--> HALF_OPEN
    HALF_OPEN --trial succeeds--> CLOSED
    HALF_OPEN --trial fails-----> OPEN (timeout starts again)

While OPEN, calls are rejected immediately with ``CircuitOpenError`` and the
dependency is not touched. That protects the dependency (no pile-up while it
recovers) and the caller (fast failure instead of waiting on timeouts).

The clock is injected, so tests control time precisely. State changes happen
only inside :meth:`CircuitBreaker.call`, exactly as in the reference used to
generate ``fixtures/regression/circuitbreaker.json``.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import threading
from collections.abc import Callable
from enum import StrEnum
from typing import TypeVar

T = TypeVar("T")


class BreakerState(StrEnum):
    """The three breaker states (values match the fixtures)."""

    CLOSED = "CLOSED"
    OPEN = "OPEN"
    HALF_OPEN = "HALF_OPEN"


class CircuitOpenError(Exception):
    """Raised instead of calling the dependency while the breaker is open.

    ``http_status = 503`` lets the API gateway answer "Service Unavailable"
    without importing this module.
    """

    http_status = 503


class CircuitBreaker:
    """Counts consecutive failures and short-circuits calls when tripped.

    Thread-safe: state is updated under a lock. In HALF_OPEN only one trial
    call is let through at a time; concurrent callers are rejected until the
    trial finishes, so a recovering service gets one request, not a stampede.
    """

    def __init__(
        self,
        failure_threshold: int,
        reset_timeout_ms: int,
        clock: Callable[[], int],
    ) -> None:
        """Create a closed breaker.

        Args:
            failure_threshold: consecutive failures that trip the breaker (>= 1).
            reset_timeout_ms: how long to stay OPEN before allowing a trial (>= 0).
            clock: returns the current time in milliseconds.

        Raises:
            ValueError: on invalid thresholds.
        """
        if failure_threshold < 1 or reset_timeout_ms < 0:
            raise ValueError("failure_threshold must be >= 1 and reset_timeout_ms >= 0")
        self._threshold = failure_threshold
        self._timeout = reset_timeout_ms
        self._clock = clock
        self._state = BreakerState.CLOSED
        self._failures = 0
        self._opened_at = 0
        self._trial_in_flight = False
        self._lock = threading.Lock()

    @property
    def state(self) -> BreakerState:
        """The state as of the last call (it does not advance with time on its own)."""
        return self._state

    @property
    def failure_count(self) -> int:
        """Consecutive failures counted while CLOSED."""
        return self._failures

    def _before_call(self) -> None:
        """Decide whether a call may proceed; raise CircuitOpenError if not."""
        with self._lock:
            if self._state is BreakerState.OPEN:
                if self._clock() - self._opened_at >= self._timeout:
                    self._state = BreakerState.HALF_OPEN
                else:
                    raise CircuitOpenError("circuit is open")
            if self._state is BreakerState.HALF_OPEN:
                if self._trial_in_flight:
                    raise CircuitOpenError("circuit is half-open; trial in progress")
                self._trial_in_flight = True

    def _on_success(self) -> None:
        with self._lock:
            self._failures = 0
            self._state = BreakerState.CLOSED
            self._trial_in_flight = False

    def _on_failure(self) -> None:
        with self._lock:
            if self._state is BreakerState.HALF_OPEN:
                # The trial failed: back to OPEN with a fresh timeout. The
                # failure counter is irrelevant here; one bad trial is enough.
                self._state = BreakerState.OPEN
                self._opened_at = self._clock()
                self._trial_in_flight = False
                return
            self._failures += 1
            if self._failures >= self._threshold:
                self._state = BreakerState.OPEN
                self._opened_at = self._clock()

    def call(self, operation: Callable[[], T]) -> T:
        """Run ``operation`` through the breaker and return its result.

        Raises:
            CircuitOpenError: if the breaker rejects the call (operation not run).
            Exception: whatever ``operation`` raised, after counting it as a failure.
        """
        self._before_call()
        try:
            result = operation()
        except Exception:
            self._on_failure()
            raise
        self._on_success()
        return result
