"""Client-side rate limiting with ``InMemoryRateLimiter`` (a token bucket), tested on a virtual clock.

Author: Animesh Kumar Dubey

Pass ``rate_limiter=InMemoryRateLimiter(...)`` to any chat model and every non-cached call
first takes a token from the bucket. Things the docstring does not shout about:

* The bucket starts **empty**: the very first call waits ``1 / requests_per_second``.
* Credit is only added once a whole token has accrued, and capped at ``max_bucket_size``
  (the burst size). Idle time does not bank unlimited credit.
* It limits *requests*, not tokens, and only inside one process. Ten pods with 5 rps each
  send 50 rps. For a shared quota use a shared limiter (Redis) or the provider's headers.
* Waiting is a polling loop (``check_every_n_seconds``); the poll interval adds latency.

The limiter calls ``time.monotonic()`` and ``time.sleep()`` from its module. :func:`virtual_time`
swaps that module's ``time`` for a fake clock, so timing behaviour is asserted exactly and the
test takes no real time. This is a test technique; never do it in application code.
"""

from __future__ import annotations

from collections.abc import Iterator
from contextlib import contextmanager
from dataclasses import dataclass, field

import langchain_core.rate_limiters as rate_limiters_module
from langchain.rate_limiters import InMemoryRateLimiter


@dataclass
class VirtualClock:
    """``monotonic()`` returns the virtual time; ``sleep(s)`` advances it instantly."""

    now: float = 0.0
    sleeps: list[float] = field(default_factory=list)

    def monotonic(self) -> float:
        return self.now

    def sleep(self, seconds: float) -> None:
        self.sleeps.append(seconds)
        self.now = round(self.now + seconds, 6)


@contextmanager
def virtual_time() -> Iterator[VirtualClock]:
    clock = VirtualClock()
    original = rate_limiters_module.time
    rate_limiters_module.time = clock  # type: ignore[assignment]
    try:
        yield clock
    finally:
        rate_limiters_module.time = original


def limiter(requests_per_second: float, burst: int = 1, poll_s: float = 0.1) -> InMemoryRateLimiter:
    return InMemoryRateLimiter(requests_per_second=requests_per_second, max_bucket_size=burst, check_every_n_seconds=poll_s)
