"""Unit tests for the Circuit Breaker pattern (microservices/circuitbreaker).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import threading

import pytest

from microservices.circuitbreaker import BreakerState, CircuitBreaker, CircuitOpenError
from tests.helpers import FakeClock

pytestmark = pytest.mark.unit


class BackendError(Exception):
    """Simulated dependency failure."""


def fail() -> str:
    raise BackendError("boom")


def ok() -> str:
    return "ok"


def test_starts_closed_and_passes_results_through() -> None:
    breaker = CircuitBreaker(2, 100, FakeClock())
    assert breaker.state is BreakerState.CLOSED
    assert breaker.call(ok) == "ok"


def test_opens_after_threshold_consecutive_failures() -> None:
    breaker = CircuitBreaker(2, 100, FakeClock())
    for _ in range(2):
        with pytest.raises(BackendError):
            breaker.call(fail)
    assert breaker.state is BreakerState.OPEN


def test_open_breaker_rejects_without_calling() -> None:
    breaker = CircuitBreaker(1, 100, FakeClock())
    with pytest.raises(BackendError):
        breaker.call(fail)
    calls: list[int] = []
    with pytest.raises(CircuitOpenError):
        breaker.call(lambda: calls.append(1))
    assert calls == []


def test_success_resets_the_failure_count() -> None:
    breaker = CircuitBreaker(2, 100, FakeClock())
    with pytest.raises(BackendError):
        breaker.call(fail)
    breaker.call(ok)
    assert breaker.failure_count == 0
    with pytest.raises(BackendError):
        breaker.call(fail)
    assert breaker.state is BreakerState.CLOSED


def test_half_open_trial_success_closes() -> None:
    clock = FakeClock()
    breaker = CircuitBreaker(1, 100, clock)
    with pytest.raises(BackendError):
        breaker.call(fail)
    clock.advance(100)
    assert breaker.call(ok) == "ok"
    assert breaker.state is BreakerState.CLOSED


def test_half_open_trial_failure_reopens() -> None:
    clock = FakeClock()
    breaker = CircuitBreaker(1, 100, clock)
    with pytest.raises(BackendError):
        breaker.call(fail)
    clock.advance(100)
    with pytest.raises(BackendError):
        breaker.call(fail)
    assert breaker.state is BreakerState.OPEN


def test_only_one_trial_in_flight_while_half_open() -> None:
    clock = FakeClock()
    breaker = CircuitBreaker(1, 100, clock)
    with pytest.raises(BackendError):
        breaker.call(fail)
    clock.advance(100)

    trial_started, release = threading.Event(), threading.Event()
    results: list[str] = []

    def slow_trial() -> str:
        trial_started.set()
        release.wait(timeout=5)
        return "trial"

    worker = threading.Thread(target=lambda: results.append(breaker.call(slow_trial)))
    worker.start()
    assert trial_started.wait(timeout=5)
    assert breaker.state.value == "HALF_OPEN"
    with pytest.raises(CircuitOpenError):
        breaker.call(ok)  # a second caller must not pile onto the recovering service
    release.set()
    worker.join(timeout=5)
    assert results == ["trial"]
    assert breaker.state is BreakerState.CLOSED


@pytest.mark.parametrize(("threshold", "timeout"), [(0, 10), (1, -1)])
def test_invalid_configuration(threshold: int, timeout: int) -> None:
    with pytest.raises(ValueError):
        CircuitBreaker(threshold, timeout, FakeClock())
