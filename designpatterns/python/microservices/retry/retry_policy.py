"""Retry with exponential backoff.

Attempt ``i`` (0-based) that fails is followed by a pause of::

    min(base_delay_ms * multiplier ** i, max_delay_ms)

and there is never a pause after the last attempt (sleeping and then giving up
would only waste the caller's time). Sleeping is injected so tests record the
delays instead of waiting. An optional ``jitter`` hook can spread retries out
in production; it defaults to none so results are deterministic.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import time
from collections.abc import Callable
from dataclasses import dataclass
from typing import TypeVar

T = TypeVar("T")


class RetryExhaustedError(Exception):
    """All attempts failed. ``attempts`` says how many; ``__cause__`` is the last error."""

    def __init__(self, attempts: int, last_error: BaseException) -> None:
        """Record the attempt count and the final error."""
        super().__init__(f"gave up after {attempts} attempt(s): {last_error}")
        self.attempts = attempts
        self.last_error = last_error


def _real_sleep(delay_ms: int) -> None:
    time.sleep(delay_ms / 1000)


@dataclass
class RetryPolicy:
    """Configuration plus the :meth:`execute` loop.

    Attributes:
        max_attempts: total tries including the first (>= 1).
        base_delay_ms: pause after the first failure.
        multiplier: growth factor between pauses (>= 1).
        max_delay_ms: cap on any single pause.
        sleeper: called with each pause in ms; defaults to ``time.sleep``.
        jitter: maps the capped delay to the delay actually slept; ``None`` = unchanged.
        retry_on: only these exception types are retried; anything else is
            raised immediately (retrying a validation error never helps).
    """

    max_attempts: int
    base_delay_ms: int
    multiplier: int = 2
    max_delay_ms: int = 10_000
    sleeper: Callable[[int], None] = _real_sleep
    jitter: Callable[[int], int] | None = None
    retry_on: tuple[type[BaseException], ...] = (Exception,)

    def __post_init__(self) -> None:
        if self.max_attempts < 1:
            raise ValueError("max_attempts must be >= 1")
        if self.base_delay_ms < 0 or self.max_delay_ms < 0 or self.multiplier < 1:
            raise ValueError("delays must be >= 0 and multiplier >= 1")

    def delay_for(self, attempt_index: int) -> int:
        """Return the capped pause after failed attempt ``attempt_index`` (0-based)."""
        # Python ints never overflow, but capping before jitter keeps the
        # contract simple: jitter sees the delay that would otherwise be used.
        growth: int = self.multiplier**attempt_index
        return min(self.base_delay_ms * growth, self.max_delay_ms)

    def execute(self, operation: Callable[[], T]) -> T:
        """Call ``operation`` until it succeeds or attempts run out.

        Raises:
            RetryExhaustedError: after ``max_attempts`` retryable failures.
            BaseException: any non-retryable error, unchanged and immediately.
        """
        for attempt_index in range(self.max_attempts):
            try:
                return operation()
            except self.retry_on as error:
                is_last = attempt_index + 1 == self.max_attempts
                if is_last:
                    raise RetryExhaustedError(self.max_attempts, error) from error
                delay = self.delay_for(attempt_index)
                if self.jitter is not None:
                    delay = self.jitter(delay)
                self.sleeper(delay)
        # Unreachable: the loop either returns or raises on the last attempt.
        raise AssertionError("unreachable")


def main() -> None:
    """Demo: retry a flaky call with exponential backoff, give up after the last attempt, skip non-retryable errors.

    The sleeper is ``list.append``, so no real time passes and the pauses are visible.

    Run from ``designpatterns/python``::

        python3 -m microservices.retry.retry_policy
    """
    print("== Retry with exponential backoff ==")
    pauses: list[int] = []
    policy = RetryPolicy(max_attempts=4, base_delay_ms=100, max_delay_ms=250, sleeper=pauses.append,
                         retry_on=(ConnectionError,))
    print(f"delay_for(0..3) -> {[policy.delay_for(i) for i in range(4)]} (doubling, capped at 250)")

    failures_left = [2]

    def flaky() -> str:
        if failures_left[0] > 0:
            failures_left[0] -= 1
            raise ConnectionError("connection reset")
        return "200 OK"

    print(f"flaky call (fails twice) -> {policy.execute(flaky)}, pauses {pauses}")
    pauses.clear()

    def always_down() -> str:
        raise ConnectionError("host unreachable")

    try:
        policy.execute(always_down)
    except RetryExhaustedError as exc:
        print(f"always failing -> error: {exc}; pauses {pauses}; last cause {exc.__cause__!r}")
    pauses.clear()

    # A bad request will not get better by retrying: it is not in retry_on, so it escapes at once.
    def bad_request() -> str:
        raise ValueError("400 Bad Request")

    try:
        policy.execute(bad_request)
    except ValueError as exc:
        print(f"non-retryable error -> error: {exc}; pauses {pauses} (no retry)")
    jittered = RetryPolicy(max_attempts=2, base_delay_ms=100, sleeper=pauses.append, jitter=lambda d: d // 2)
    try:
        jittered.execute(always_down)
    except RetryExhaustedError:
        print(f"with jitter d -> d // 2 -> pauses {pauses}")
    try:
        RetryPolicy(max_attempts=0, base_delay_ms=100)
    except ValueError as exc:
        print(f"RetryPolicy(max_attempts=0) -> error: {exc}")


if __name__ == "__main__":
    main()
