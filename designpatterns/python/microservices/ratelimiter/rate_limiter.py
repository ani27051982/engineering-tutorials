"""Rate Limiter: a token bucket per API key at the edge of a service.

Each API key owns a bucket of ``capacity`` tokens that refills at
``refill_per_second`` tokens per second. A request takes one token; with no
token left it is rejected and told how long to wait (``retry_after_ms``, the
value behind an HTTP ``429`` + ``Retry-After`` answer).

Integer maths only. The bucket counts **milli-tokens** (1 token = 1000), so
refilling ``r`` tokens per second is exactly ``r`` milli-tokens per
millisecond: ``elapsed_ms * r`` with no division and no rounding. Rounding a
refill down to whole tokens and then moving the "last refill" time forward
would silently throw away the fraction on every request; that is the classic
bug this representation avoids.

The clock is injected (milliseconds), so tests move time by hand. Behaviour
matches ``fixtures/regression/ratelimiter.json``.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import threading
from collections.abc import Callable
from dataclasses import dataclass

MILLI_PER_TOKEN = 1000


@dataclass(frozen=True)
class RateLimitDecision:
    """The answer to one request.

    Attributes:
        allowed: whether the request may proceed.
        retry_after_ms: 0 when allowed; otherwise the wait after which one
            token will be available (rounded up, so waiting exactly this long works).
        remaining: whole tokens left after this request (0 when rejected).
    """

    allowed: bool
    retry_after_ms: int
    remaining: int


@dataclass
class _Bucket:
    milli_tokens: int
    last_refill_ms: int


class RateLimiter:
    """Per-key token buckets with optional per-key limits.

    Buckets are created lazily and full, on a key's first request. Keys never
    share a bucket, so one noisy client cannot use up another's allowance.
    Thread-safe: every decision happens under one lock.
    """

    def __init__(self, capacity: int, refill_per_second: int, clock: Callable[[], int]) -> None:
        """Create a limiter with default limits for every key.

        Args:
            capacity: bucket size in tokens, the largest burst a key may send (>= 1).
            refill_per_second: tokens added per second (>= 1).
            clock: returns the current time in milliseconds.

        Raises:
            ValueError: on invalid limits.
        """
        _check_limits(capacity, refill_per_second)
        self._default = (capacity, refill_per_second)
        self._clock = clock
        self._overrides: dict[str, tuple[int, int]] = {}
        self._buckets: dict[str, _Bucket] = {}
        self._lock = threading.Lock()

    def limits_for(self, api_key: str) -> tuple[int, int]:
        """The ``(capacity, refill_per_second)`` that apply to ``api_key``."""
        return self._overrides.get(api_key, self._default)

    def try_acquire(self, api_key: str) -> RateLimitDecision:
        """Take one token from ``api_key``'s bucket if it has one.

        Raises:
            ValueError: if ``api_key`` is empty.
        """
        if not api_key:
            raise ValueError("api_key must not be empty")
        with self._lock:
            bucket = self._refilled(api_key)
            _, rate = self.limits_for(api_key)
            if bucket.milli_tokens >= MILLI_PER_TOKEN:
                bucket.milli_tokens -= MILLI_PER_TOKEN
                return RateLimitDecision(True, 0, bucket.milli_tokens // MILLI_PER_TOKEN)
            deficit = MILLI_PER_TOKEN - bucket.milli_tokens
            # Ceiling division: rounding down would tell the client to come
            # back a millisecond too early, and it would be rejected again.
            return RateLimitDecision(False, -(-deficit // rate), 0)

    def set_override(self, api_key: str, capacity: int, refill_per_second: int) -> None:
        """Give ``api_key`` its own limits from now on.

        An existing bucket is first refilled up to now at the old rate, then
        clamped to the new capacity: an override never hands out free tokens.

        Raises:
            ValueError: on an empty key or invalid limits.
        """
        if not api_key:
            raise ValueError("api_key must not be empty")
        _check_limits(capacity, refill_per_second)
        with self._lock:
            bucket = self._refilled(api_key) if api_key in self._buckets else None
            self._overrides[api_key] = (capacity, refill_per_second)
            if bucket is not None:
                bucket.milli_tokens = min(bucket.milli_tokens, capacity * MILLI_PER_TOKEN)

    def _refilled(self, api_key: str) -> _Bucket:
        """Return the key's bucket, created full or topped up to now."""
        now = self._clock()
        capacity, rate = self.limits_for(api_key)
        bucket = self._buckets.get(api_key)
        if bucket is None:
            bucket = _Bucket(capacity * MILLI_PER_TOKEN, now)
            self._buckets[api_key] = bucket
            return bucket
        elapsed = now - bucket.last_refill_ms
        # A clock that jumps backwards must neither drain the bucket nor move
        # last_refill back (which would refill the same interval twice later).
        if elapsed > 0:
            bucket.milli_tokens = min(capacity * MILLI_PER_TOKEN, bucket.milli_tokens + elapsed * rate)
            bucket.last_refill_ms = now
        return bucket


def _check_limits(capacity: int, refill_per_second: int) -> None:
    if capacity < 1 or refill_per_second < 1:
        raise ValueError("capacity and refill_per_second must be >= 1")


def main() -> None:
    """Demo: a token bucket per API key: burst, reject with retry-after, refill over time, per-key override.

    Time is a fake millisecond clock, so refills are deterministic.

    Run from ``designpatterns/python``::

        python3 -m microservices.ratelimiter.rate_limiter
    """
    print("== Rate Limiter (token bucket) ==")
    now = [0]
    limiter = RateLimiter(capacity=3, refill_per_second=2, clock=lambda: now[0])

    def ask(key: str) -> str:
        d = limiter.try_acquire(key)
        return f"allowed={d.allowed} remaining={d.remaining} retry_after_ms={d.retry_after_ms}"

    # A full bucket allows a burst of `capacity` requests.
    for i in range(1, 5):
        print(f"t=0 ms key-a request {i} -> {ask('key-a')}")
    print(f"t=0 ms key-b request 1 -> {ask('key-b')} (each key has its own bucket)")
    now[0] = 500  # 2 tokens per second -> 1 token after 500 ms
    print(f"t=500 ms key-a -> {ask('key-a')}")
    print(f"t=500 ms key-a -> {ask('key-a')}")
    limiter.set_override("partner", capacity=10, refill_per_second=5)
    print(f"set_override('partner', 10, 5) -> limits_for('partner') {limiter.limits_for('partner')}")
    print(f"t=500 ms partner -> {ask('partner')}")
    try:
        limiter.try_acquire("")
    except ValueError as exc:
        print(f"try_acquire('') -> error: {exc}")


if __name__ == "__main__":
    main()
