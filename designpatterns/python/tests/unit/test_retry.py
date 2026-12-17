"""Unit tests for the Retry pattern (microservices/retry).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Callable

import pytest

from microservices.retry import RetryExhaustedError, RetryPolicy

pytestmark = pytest.mark.unit


class Transient(Exception):
    """A failure worth retrying."""


def flaky(failures: int) -> tuple[Callable[[], str], list[int]]:
    """Return an operation that fails ``failures`` times, then succeeds, plus a call counter."""
    calls: list[int] = []

    def operation() -> str:
        calls.append(1)
        if len(calls) <= failures:
            raise Transient(f"failure {len(calls)}")
        return "done"

    return operation, calls


def policy(
    slept: list[int],
    *,
    max_attempts: int = 4,
    base_delay_ms: int = 100,
    multiplier: int = 2,
    jitter: Callable[[int], int] | None = None,
    retry_on: tuple[type[BaseException], ...] = (Exception,),
) -> RetryPolicy:
    """The fixture's standard config (4 attempts, 100 ms doubling, 300 ms cap), recording sleeps."""
    return RetryPolicy(
        max_attempts=max_attempts,
        base_delay_ms=base_delay_ms,
        multiplier=multiplier,
        max_delay_ms=300,
        sleeper=slept.append,
        jitter=jitter,
        retry_on=retry_on,
    )


def test_success_first_time_never_sleeps() -> None:
    slept: list[int] = []
    operation, calls = flaky(0)
    assert policy(slept).execute(operation) == "done"
    assert (len(calls), slept) == (1, [])


def test_backoff_grows_and_is_capped() -> None:
    slept: list[int] = []
    operation, calls = flaky(3)
    assert policy(slept).execute(operation) == "done"
    assert len(calls) == 4
    assert slept == [100, 200, 300]


def test_gives_up_after_max_attempts() -> None:
    slept: list[int] = []
    operation, calls = flaky(10)
    with pytest.raises(RetryExhaustedError) as info:
        policy(slept).execute(operation)
    assert info.value.attempts == 4
    assert isinstance(info.value.__cause__, Transient)
    assert len(calls) == 4
    assert slept == [100, 200, 300]  # no sleep after the final attempt


def test_non_retryable_error_is_raised_immediately() -> None:
    slept: list[int] = []
    calls: list[int] = []

    def invalid() -> str:
        calls.append(1)
        raise ValueError("bad input")

    with pytest.raises(ValueError):
        policy(slept, retry_on=(Transient,)).execute(invalid)
    assert (len(calls), slept) == (1, [])


def test_jitter_hook_changes_the_slept_delay() -> None:
    slept: list[int] = []
    operation, _ = flaky(2)
    policy(slept, jitter=lambda d: d // 2).execute(operation)
    assert slept == [50, 100]


def test_delay_for_formula() -> None:
    retry = RetryPolicy(max_attempts=6, base_delay_ms=50, multiplier=3, max_delay_ms=1000, sleeper=lambda _: None)
    assert [retry.delay_for(i) for i in range(5)] == [50, 150, 450, 1000, 1000]


@pytest.mark.parametrize(
    ("max_attempts", "base_delay_ms", "multiplier"), [(0, 100, 2), (4, -1, 2), (4, 100, 0)]
)
def test_invalid_configuration(max_attempts: int, base_delay_ms: int, multiplier: int) -> None:
    with pytest.raises(ValueError):
        policy([], max_attempts=max_attempts, base_delay_ms=base_delay_ms, multiplier=multiplier)
