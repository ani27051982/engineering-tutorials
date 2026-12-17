"""Unit tests for the Timeout pattern (microservices/timeout).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from microservices.timeout import (
    CallTimeoutError,
    Deadline,
    DeadlineExceededError,
    SimulatedDownstream,
    TimeLimiter,
)
from tests.helpers import FakeClock

pytestmark = pytest.mark.unit


def test_time_limiter_returns_a_fast_answer() -> None:
    clock = FakeClock()
    assert TimeLimiter(clock).call(100, SimulatedDownstream(clock, 40, "price")) == "price"
    assert clock.now == 40


def test_time_limiter_gives_up_at_the_timeout() -> None:
    clock = FakeClock()
    with pytest.raises(CallTimeoutError) as info:
        TimeLimiter(clock).call(100, SimulatedDownstream(clock, 250, "late"))
    assert info.value.http_status == 504
    assert clock.now == 100  # the caller waited only as long as its timeout


def test_finishing_exactly_at_the_timeout_is_in_time() -> None:
    clock = FakeClock()
    assert TimeLimiter(clock).call(100, SimulatedDownstream(clock, 100, "ok")) == "ok"


def test_a_downstream_that_ignores_its_timeout_is_still_a_timeout() -> None:
    clock = FakeClock()

    def ignores_timeout(_timeout_ms: int) -> str:
        clock.advance(500)
        return "too late"

    with pytest.raises(CallTimeoutError):
        TimeLimiter(clock).call(100, ignores_timeout)


def test_deadline_passes_down_the_remaining_budget() -> None:
    clock = FakeClock()
    deadline = Deadline(clock, 1000)
    given: list[int] = []

    def recording(timeout_ms: int) -> int:
        given.append(timeout_ms)
        clock.advance(300)
        return timeout_ms

    deadline.call(recording)
    deadline.call(recording, timeout_ms=500)
    deadline.call(recording, timeout_ms=10_000)
    assert given == [1000, 500, 400]
    assert deadline.remaining_ms() == 100


def test_spent_deadline_stops_without_calling() -> None:
    clock = FakeClock()
    deadline = Deadline(clock, 100)
    slow = SimulatedDownstream(clock, 500, "x")
    with pytest.raises(CallTimeoutError):
        deadline.call(slow)
    assert deadline.is_expired()
    with pytest.raises(DeadlineExceededError):
        deadline.call(slow)
    assert slow.calls == 1


def test_remaining_never_goes_negative() -> None:
    clock = FakeClock()
    deadline = Deadline(clock, 50)
    clock.advance(80)
    assert deadline.remaining_ms() == 0


def test_invalid_arguments() -> None:
    clock = FakeClock()
    with pytest.raises(ValueError):
        Deadline(clock, -1)
    with pytest.raises(ValueError):
        TimeLimiter(clock).call(0, SimulatedDownstream(clock, 1, "x"))
    with pytest.raises(ValueError):
        Deadline(clock, 100).call(SimulatedDownstream(clock, 1, "x"), timeout_ms=0)
    with pytest.raises(ValueError):
        SimulatedDownstream(clock, -5, "x")
