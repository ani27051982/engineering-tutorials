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


def test_forget_lets_the_next_caller_start_a_new_call():
    flight = SingleFlight()
    release = threading.Event()
    first = []
    t = threading.Thread(target=lambda: first.append(flight.do("k", lambda: release.wait(5) and "old")))
    t.start()
    wait_until(lambda: flight.in_flight("k"))
    flight.forget("k")
    flight.forget("never started")  # harmless
    started, go = threading.Event(), threading.Event()
    second = []

    def new():
        started.set()
        go.wait(5)
        return "new"

    u = threading.Thread(target=lambda: second.append(flight.do("k", new)))
    u.start()
    assert started.wait(5)  # it did not join the first call
    release.set()
    t.join(5)
    assert first == [("old", False)]
    assert flight.in_flight("k")  # the old call ended without removing the new one
    go.set()
    u.join(5)
    assert second == [("new", False)] and not flight.in_flight("k")


def test_loader_counts_one_miss_per_miss_and_peeks_for_the_double_check():
    cache = TTLCache(ttl=10, clock=FakeClock())
    loader = CoalescingLoader(cache, lambda k: k.upper())
    assert loader.get_with_source("a") == ("A", "load")
    assert loader.get_with_source("a") == ("A", "hit")
    assert (cache.stats.hits, cache.stats.misses) == (1, 1) and cache.stats.hit_ratio == 0.5


def test_late_leader_that_finds_the_value_reports_a_hit_and_runs_no_load():
    """A caller misses, and before it becomes leader a previous leader fills the cache."""
    loads = []
    cache = TTLCache(ttl=10, clock=FakeClock())
    loader = CoalescingLoader(cache, lambda k: loads.append(k) or "v")

    class FilledInBetween(SingleFlight):
        def do(self, key, fn):
            cache.put(key, "v")
            return super().do(key, fn)

    loader.flight = FilledInBetween()
    assert loader.get_with_source("k") == ("v", "hit")
    assert loads == []


def test_failed_or_cancelled_loads_leave_no_token_behind():
    loader = CoalescingLoader(TTLCache(ttl=10, clock=FakeClock()), lambda k: 1 / 0)
    with pytest.raises(ZeroDivisionError):
        loader.get("k")
    loader.loader = lambda k: loader.invalidate(k) or "read before the write"
    assert loader.get("k") == "read before the write"
    assert "k" not in loader.cache and loader._tokens == {}


def test_coalescing_loader_does_not_cache_none():
    loads = []
    loader = CoalescingLoader(TTLCache(ttl=10, clock=FakeClock()), lambda k: loads.append(k))
    assert loader.get("x") is None
    assert loader.get("x") is None
    assert len(loads) == 2
