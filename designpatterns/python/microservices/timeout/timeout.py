"""Timeout: never wait longer than the answer is worth.

Two ideas, both on an injected millisecond clock:

* **Per-call timeout** (:class:`TimeLimiter`): a downstream call gets at most
  ``timeout_ms``. If it has not answered by then the caller stops waiting and
  gets :class:`CallTimeoutError`, instead of holding a thread (and the user)
  hostage to a slow dependency.
* **Deadline propagation** (:class:`Deadline`): the whole request has a budget
  (say 1000 ms). Every downstream call is given only what is *left* of it,
  and once the budget is spent no further calls are made at all
  (:class:`DeadlineExceededError`). Without this, three calls with a 1000 ms
  timeout each could keep a 1000 ms request busy for three seconds, long after
  its caller gave up.

A downstream call is any callable ``downstream(timeout_ms) -> value`` that
promises not to take longer than ``timeout_ms`` (a real one passes it on as a
socket or RPC deadline). :class:`SimulatedDownstream` is the in-process
stand-in used by the lesson: it "takes" a known time on the fake clock.
Behaviour matches ``fixtures/regression/timeout.json``.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Callable
from typing import Generic, Protocol, TypeVar

T = TypeVar("T")

#: A downstream call: receives its timeout in ms, returns a value or raises.
Downstream = Callable[[int], T]


class CallTimeoutError(TimeoutError):
    """A downstream call did not answer within its timeout. ``http_status = 504``."""

    http_status = 504


class DeadlineExceededError(TimeoutError):
    """The request's budget was spent, so the call was not made. ``http_status = 504``."""

    http_status = 504


class SimulationClock(Protocol):
    """A millisecond clock that the simulation can move forward."""

    def __call__(self) -> int:
        """Return the current time in ms."""
        ...

    def advance(self, delta_ms: int) -> None:
        """Move time forward by ``delta_ms``."""
        ...


class SimulatedDownstream(Generic[T]):
    """A fake network call that takes ``duration_ms`` on the injected clock.

    When ``duration_ms`` is more than the timeout it is given, the clock moves
    only by the timeout (that is when the caller stopped waiting) and
    :class:`CallTimeoutError` is raised; otherwise the clock moves by
    ``duration_ms`` and ``value`` is returned.
    """

    def __init__(self, clock: SimulationClock, duration_ms: int, value: T) -> None:
        """Describe the call.

        Raises:
            ValueError: if ``duration_ms`` is negative.
        """
        if duration_ms < 0:
            raise ValueError("duration_ms must be >= 0")
        self._clock = clock
        self.duration_ms = duration_ms
        self.value = value
        self.calls = 0

    def __call__(self, timeout_ms: int) -> T:
        """Take ``min(duration_ms, timeout_ms)`` of simulated time."""
        self.calls += 1
        if self.duration_ms > timeout_ms:
            self._clock.advance(timeout_ms)
            raise CallTimeoutError(f"no answer within {timeout_ms} ms")
        self._clock.advance(self.duration_ms)
        return self.value


class TimeLimiter:
    """Runs one downstream call with a timeout and enforces it afterwards."""

    def __init__(self, clock: Callable[[], int]) -> None:
        """Use ``clock`` (ms) to measure how long calls take."""
        self._clock = clock

    def call(self, timeout_ms: int, downstream: Downstream[T]) -> T:
        """Call ``downstream(timeout_ms)`` and return its value.

        A downstream that answers *after* its timeout has broken its promise;
        its late value is discarded, because the caller's own budget has
        already moved on. Finishing exactly at the timeout is in time.

        Raises:
            ValueError: if ``timeout_ms < 1``.
            CallTimeoutError: the call took longer than ``timeout_ms``.
        """
        if timeout_ms < 1:
            raise ValueError("timeout_ms must be >= 1")
        started = self._clock()
        value = downstream(timeout_ms)
        elapsed = self._clock() - started
        if elapsed > timeout_ms:
            raise CallTimeoutError(f"answered after {elapsed} ms, timeout was {timeout_ms} ms")
        return value


class Deadline:
    """A request budget that starts when the object is created."""

    def __init__(self, clock: Callable[[], int], budget_ms: int) -> None:
        """Start a budget of ``budget_ms`` now.

        Raises:
            ValueError: if ``budget_ms`` is negative.
        """
        if budget_ms < 0:
            raise ValueError("budget_ms must be >= 0")
        self._clock = clock
        self._limiter = TimeLimiter(clock)
        self.expires_at = clock() + budget_ms

    def remaining_ms(self) -> int:
        """Budget left, never negative."""
        return max(0, self.expires_at - self._clock())

    def is_expired(self) -> bool:
        """True once nothing is left."""
        return self.remaining_ms() == 0

    def call(self, downstream: Downstream[T], timeout_ms: int | None = None) -> T:
        """Call ``downstream`` with the remaining budget, capped by ``timeout_ms``.

        Raises:
            ValueError: if ``timeout_ms`` is given and ``< 1``.
            DeadlineExceededError: no budget left; ``downstream`` is not called.
            CallTimeoutError: the call used up its timeout.
        """
        if timeout_ms is not None and timeout_ms < 1:
            raise ValueError("timeout_ms must be >= 1")
        remaining = self.remaining_ms()
        if remaining == 0:
            raise DeadlineExceededError("request budget spent; call not made")
        limit = remaining if timeout_ms is None else min(remaining, timeout_ms)
        return self._limiter.call(limit, downstream)
