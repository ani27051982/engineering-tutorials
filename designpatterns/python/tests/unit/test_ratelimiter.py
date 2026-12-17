"""Unit tests for the Rate Limiter pattern (microservices/ratelimiter).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from microservices.ratelimiter import RateLimitDecision, RateLimiter
from tests.helpers import FakeClock

pytestmark = pytest.mark.unit


def test_burst_up_to_capacity_then_rejected_with_retry_after() -> None:
    clock = FakeClock()
    limiter = RateLimiter(capacity=2, refill_per_second=1, clock=clock)
    assert limiter.try_acquire("k") == RateLimitDecision(True, 0, 1)
    assert limiter.try_acquire("k") == RateLimitDecision(True, 0, 0)
    assert limiter.try_acquire("k") == RateLimitDecision(False, 1000, 0)
    clock.advance(400)
    assert limiter.try_acquire("k").retry_after_ms == 600


def test_waiting_exactly_retry_after_succeeds() -> None:
    clock = FakeClock()
    limiter = RateLimiter(1, 3, clock)
    limiter.try_acquire("k")
    wait = limiter.try_acquire("k").retry_after_ms
    assert wait == 334  # ceil(1000 / 3)
    clock.advance(wait)
    assert limiter.try_acquire("k").allowed


def test_keys_do_not_share_a_bucket() -> None:
    limiter = RateLimiter(1, 1, FakeClock())
    assert limiter.try_acquire("a").allowed
    assert not limiter.try_acquire("a").allowed
    assert limiter.try_acquire("b").allowed


def test_refill_never_exceeds_capacity() -> None:
    clock = FakeClock()
    limiter = RateLimiter(2, 100, clock)
    limiter.try_acquire("k")
    clock.advance(3_600_000)
    assert limiter.try_acquire("k").remaining == 1


def test_override_applies_to_one_key_only() -> None:
    limiter = RateLimiter(1, 1, FakeClock())
    limiter.set_override("partner", 10, 10)
    assert limiter.limits_for("partner") == (10, 10)
    assert limiter.limits_for("other") == (1, 1)
    assert limiter.try_acquire("partner").remaining == 9
    assert limiter.try_acquire("other").remaining == 0


def test_override_clamps_but_never_adds_tokens() -> None:
    clock = FakeClock()
    limiter = RateLimiter(5, 1, clock)
    limiter.try_acquire("k")  # 4 tokens left
    limiter.set_override("k", 2, 1)
    assert limiter.try_acquire("k").remaining == 1
    limiter.set_override("k", 50, 1)
    assert limiter.try_acquire("k").remaining == 0


@pytest.mark.parametrize(("capacity", "refill"), [(0, 1), (1, 0), (-1, 5)])
def test_invalid_limits(capacity: int, refill: int) -> None:
    with pytest.raises(ValueError):
        RateLimiter(capacity, refill, FakeClock())
    with pytest.raises(ValueError):
        RateLimiter(1, 1, FakeClock()).set_override("k", capacity, refill)


def test_empty_key_is_rejected() -> None:
    limiter = RateLimiter(1, 1, FakeClock())
    with pytest.raises(ValueError):
        limiter.try_acquire("")
    with pytest.raises(ValueError):
        limiter.set_override("", 1, 1)
