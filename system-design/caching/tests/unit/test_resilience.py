"""Unit tests for retries with full-jitter backoff and the retry budget.

Author: Animesh Kumar Dubey
"""

import random
import sys
import threading

import pytest

from caching.resilience import RetryBudget, backoff_delay, call_with_retries

pytestmark = pytest.mark.unit


def test_backoff_is_capped_and_jittered():
    rng = random.Random(1)
    delays = [backoff_delay(a, base=0.01, cap=0.05, rng=rng) for a in range(10)]
    bounds = [min(0.05, 0.01 * 2 ** a) for a in range(10)]
    assert all(0 <= d <= b for d, b in zip(delays, bounds))
    assert len(set(delays)) == len(delays)  # jitter: no two clients sleep the same


def test_retries_until_success_and_sleeps_between_attempts():
    calls, sleeps, retried = [], [], []

    def flaky():
        calls.append(1)
        if len(calls) < 3:
            raise TimeoutError("slow")
        return "ok"

    result = call_with_retries(flaky, attempts=3, base=0.01, cap=0.1, rng=random.Random(2),
                               sleep=sleeps.append, on_retry=lambda a, e, d: retried.append(a))
    assert result == "ok" and len(calls) == 3 and len(sleeps) == 2 and retried == [0, 1]


def test_gives_up_after_attempts_and_reraises_last_error():
    sleeps = []
    with pytest.raises(ConnectionError):
        call_with_retries(lambda: (_ for _ in ()).throw(ConnectionError("down")), attempts=2,
                          rng=random.Random(0), sleep=sleeps.append)
    assert len(sleeps) == 1


def test_non_retryable_error_is_raised_at_once():
    sleeps = []
    with pytest.raises(KeyError):
        call_with_retries(lambda: {}["missing"], attempts=5, sleep=sleeps.append)
    assert sleeps == []


def test_retry_budget_allows_a_share_of_traffic():
    budget = RetryBudget(ratio=0.1, max_tokens=1.0)
    budget.tokens = 0.0
    allowed = 0
    for _ in range(100):
        budget.deposit()
        if budget.try_spend():
            allowed += 1
    assert allowed == 9 or allowed == 10  # about 10% of 100 requests (float rounding)
    assert budget.denied == 100 - allowed


def test_retry_budget_counts_every_deposit_of_every_thread():
    budget = RetryBudget(ratio=0.5, max_tokens=1e9)
    budget.tokens = 0.0
    interval = sys.getswitchinterval()
    sys.setswitchinterval(1e-6)  # switch threads often, so a lost update would show
    try:
        threads = [threading.Thread(target=lambda: [budget.deposit() for _ in range(20_000)]) for _ in range(4)]
        for t in threads:
            t.start()
        for t in threads:
            t.join()
    finally:
        sys.setswitchinterval(interval)
    assert budget.tokens == 40_000
