"""Retries with capped exponential backoff and full jitter.

A cache miss goes to the database. If that read times out, retrying is
reasonable (a read is idempotent), but retrying *immediately* and *in step*
with every other client turns a short database hiccup into a retry storm:
N clients x R retries arrive at the same instants, exactly when the database
is weakest.

Two rules prevent that (AWS Architecture Blog, "Exponential Backoff And
Jitter", 2015):

* back off exponentially, with a cap: ``min(cap, base * 2**attempt)``;
* use *full jitter*: sleep a uniformly random time in ``[0, that bound]`` so
  clients that failed together do not retry together.

Plus a small, fixed number of attempts, and only for errors that a retry can
fix (timeouts, dropped connections), never for "row not found".

Time and randomness are injected (``sleep``, ``rng``) so tests and the
simulation run on a virtual clock.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import random
import threading
import time
from collections.abc import Callable
from typing import Any, TypeVar

T = TypeVar("T")

#: Errors worth retrying: the operation may succeed if tried again.
RETRYABLE: tuple[type[BaseException], ...] = (TimeoutError, ConnectionError)


def backoff_delay(attempt: int, base: float, cap: float, rng: random.Random) -> float:
    """Full-jitter delay before retry number ``attempt`` (0 for the first retry)."""
    if attempt < 0:
        raise ValueError("attempt must not be negative")
    return rng.uniform(0.0, min(cap, base * (2 ** attempt)))


def call_with_retries(
    fn: Callable[[], T],
    attempts: int = 3,
    base: float = 0.005,
    cap: float = 0.05,
    rng: random.Random | None = None,
    sleep: Callable[[float], Any] = time.sleep,
    retry_on: tuple[type[BaseException], ...] = RETRYABLE,
    on_retry: Callable[[int, BaseException, float], Any] | None = None,
) -> T:
    """Call ``fn`` up to ``attempts`` times, backing off with full jitter between tries.

    ``on_retry(attempt, error, delay)`` is called before each sleep (metrics,
    logs). The last error is re-raised when every attempt failed; errors not
    in ``retry_on`` are raised at once.
    """
    if attempts <= 0:
        raise ValueError("attempts must be positive")
    rng = rng or random.Random()
    for attempt in range(attempts):
        try:
            return fn()
        except retry_on as exc:
            if attempt == attempts - 1:
                raise
            delay = backoff_delay(attempt, base, cap, rng)
            if on_retry is not None:
                on_retry(attempt, exc, delay)
            sleep(delay)
    raise AssertionError("unreachable")


class RetryBudget:
    """Cap retries at a share of normal traffic (the retry budget of Finagle and gRPC).

    Backoff spreads retries in time but does not limit how many there are.
    When the database is saturated, *every* request fails and *every* request
    retries, so retries multiply the load exactly when there is no capacity
    left: a retry storm. A budget fixes the ratio: each first attempt deposits
    ``ratio`` tokens (0.1 = retries may add at most 10% load), each retry
    spends one, and with an empty bucket the error is returned instead.
    The bucket starts full, so the first ``max_tokens`` retries are free.
    Thread-safe: every request thread of a server shares one budget.
    """

    def __init__(self, ratio: float = 0.1, max_tokens: float = 100.0) -> None:
        """Allow about ``ratio`` retries per request, banking at most ``max_tokens``."""
        if ratio < 0 or max_tokens <= 0:
            raise ValueError("ratio must be >= 0 and max_tokens > 0")
        self.ratio = ratio
        self.max_tokens = max_tokens
        self.tokens = max_tokens
        self.denied = 0
        self._lock = threading.Lock()

    def deposit(self) -> None:
        """Record one first attempt."""
        with self._lock:
            self.tokens = min(self.max_tokens, self.tokens + self.ratio)

    def try_spend(self) -> bool:
        """Take one token for a retry; False (and counted) when the budget is empty."""
        with self._lock:
            if self.tokens >= 1.0:
                self.tokens -= 1.0
                return True
            self.denied += 1
            return False
