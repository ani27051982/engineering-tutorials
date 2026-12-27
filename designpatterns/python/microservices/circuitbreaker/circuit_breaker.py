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
    A call that started before the last state change no longer counts when it
    finishes: a slow old success must not close an open breaker.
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
        self._period = 0
        self._lock = threading.Lock()

    @property
    def state(self) -> BreakerState:
        """The state as of the last call (it does not advance with time on its own)."""
        return self._state

    @property
    def failure_count(self) -> int:
        """Consecutive failures counted while CLOSED."""
        return self._failures

    def _enter(self, state: BreakerState) -> None:
        # Called with the lock held. A new period starts: outcomes of calls that
        # were let through in an earlier one no longer count.
        self._state = state
        self._period += 1

    def _before_call(self) -> int:
        """Let a call through and return the current period; raise CircuitOpenError if not."""
        with self._lock:
            if self._state is BreakerState.HALF_OPEN:
                raise CircuitOpenError("circuit is half-open; trial in progress")
            if self._state is BreakerState.OPEN:
                if self._clock() - self._opened_at < self._timeout:
                    raise CircuitOpenError("circuit is open")
                self._enter(BreakerState.HALF_OPEN)  # this call is the trial
            return self._period

    def _on_success(self, period: int) -> None:
        with self._lock:
            if period != self._period:
                return  # started before the breaker changed state: old news
            self._failures = 0
            if self._state is BreakerState.HALF_OPEN:
                self._enter(BreakerState.CLOSED)

    def _on_failure(self, period: int) -> None:
        with self._lock:
            if period != self._period:
                return
            if self._state is BreakerState.CLOSED:
                self._failures += 1
                if self._failures < self._threshold:
                    return
            # Threshold reached, or the trial failed (one bad trial is enough):
            # OPEN with a fresh timeout.
            self._enter(BreakerState.OPEN)
            self._opened_at = self._clock()

    def call(self, operation: Callable[[], T]) -> T:
        """Run ``operation`` through the breaker and return its result.

        Raises:
            CircuitOpenError: if the breaker rejects the call (operation not run).
            Exception: whatever ``operation`` raised, after counting it as a failure.
        """
        period = self._before_call()
        try:
            result = operation()
        except BaseException:  # also KeyboardInterrupt: a trial must always end
            self._on_failure(period)
            raise
        self._on_success(period)
        return result


def main() -> None:
    """Demo: the breaker trips after repeated failures, short-circuits, then recovers through HALF_OPEN.

    Time is a fake millisecond clock, so the reset timeout is deterministic.

    Run from ``designpatterns/python``::

        python3 -m microservices.circuitbreaker.circuit_breaker
    """
    print("== Circuit Breaker ==")
    now = [0]
    breaker = CircuitBreaker(failure_threshold=2, reset_timeout_ms=1_000, clock=lambda: now[0])
    backend = {"up": False, "calls": 0}

    def call_backend() -> str:
        backend["calls"] += 1
        if not backend["up"]:
            raise ConnectionError("payments service refused the connection")
        return "paid"

    def attempt(label: str) -> None:
        try:
            result = breaker.call(call_backend)
            print(f"{label} -> {result} (state {breaker.state}, backend calls {backend['calls']})")
        except CircuitOpenError as exc:
            print(f"{label} -> short-circuited: {exc} (state {breaker.state}, backend calls {backend['calls']})")
        except ConnectionError as exc:
            print(f"{label} -> error: {exc} (state {breaker.state}, failures {breaker.failure_count})")

    attempt("call 1 (backend down)")
    attempt("call 2 (backend down)")
    # OPEN: the failing backend is not called at all, so it gets time to recover.
    now[0] = 500
    attempt("call 3 at 500 ms")
    now[0] = 1_000
    backend["up"] = True
    # After the reset timeout one trial call goes through (HALF_OPEN); success closes the breaker.
    attempt("call 4 at 1000 ms (backend back)")
    attempt("call 5")
    try:
        CircuitBreaker(failure_threshold=0, reset_timeout_ms=1_000, clock=lambda: 0)
    except ValueError as exc:
        print(f"CircuitBreaker(failure_threshold=0) -> error: {exc}")


if __name__ == "__main__":
    main()
