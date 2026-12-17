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
