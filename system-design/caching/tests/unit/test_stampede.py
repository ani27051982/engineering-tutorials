"""Unit tests for example 5: single-flight request coalescing.

Author: Animesh Kumar Dubey
"""

import threading

import pytest

from caching import CoalescingLoader, FakeClock, SingleFlight, TTLCache

pytestmark = pytest.mark.unit


def wait_until(predicate, timeout=5.0):
    """Poll ``predicate`` with a short Event wait; fail the test on timeout."""
    tick = threading.Event()
    for _ in range(int(timeout / 0.005)):
        if predicate():
            return
        tick.wait(0.005)
    raise AssertionError("condition not reached in time")


def test_single_caller_runs_function_and_is_not_shared():
    flight = SingleFlight()
    assert flight.do("k", lambda: 42) == (42, False)
    assert flight.executions == 1 and not flight.in_flight("k")


def test_concurrent_callers_share_one_execution():
    flight = SingleFlight()
    release = threading.Event()
    calls = []

    def slow():
        calls.append(1)
        release.wait(5)
        return "value"

    results = []
    threads = [threading.Thread(target=lambda: results.append(flight.do("k", slow))) for _ in range(8)]
    for t in threads:
        t.start()
    wait_until(lambda: flight.pending_waiters("k") == 7)
    release.set()
    for t in threads:
        t.join(5)
    assert len(calls) == 1
    assert sorted(shared for _, shared in results) == [False] + [True] * 7
    assert {value for value, _ in results} == {"value"}


def test_different_keys_do_not_block_each_other():
    flight = SingleFlight()
    release = threading.Event()
    t = threading.Thread(target=lambda: flight.do("slow", lambda: release.wait(5)))
    t.start()
    wait_until(lambda: flight.in_flight("slow"))
    assert flight.do("fast", lambda: 1) == (1, False)
    release.set()
    t.join(5)


def test_sequential_calls_run_again():
    """Single-flight is not a cache: once a call finishes, the next one runs."""
    flight = SingleFlight()
    flight.do("k", lambda: 1)
    flight.do("k", lambda: 2)
    assert flight.executions == 2


def test_coalescing_loader_caches_and_reloads_after_expiry():
    clock = FakeClock()
    loads = []
    loader = CoalescingLoader(TTLCache(ttl=10, clock=clock), lambda k: loads.append(k) or k.upper())
    assert loader.get("a") == "A"
    assert loader.get("a") == "A"
    assert loads == ["a"]
    clock.advance(10)
    assert loader.get("a") == "A"
    assert loads == ["a", "a"]


def test_coalescing_loader_does_not_cache_none():
    loads = []
    loader = CoalescingLoader(TTLCache(ttl=10, clock=FakeClock()), lambda k: loads.append(k))
    assert loader.get("x") is None
    assert loader.get("x") is None
    assert len(loads) == 2
