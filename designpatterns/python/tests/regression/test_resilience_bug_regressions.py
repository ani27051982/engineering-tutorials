"""Named regressions for the resilience lessons (bulkhead, ratelimiter, timeout, fallback, healthcheck).

Each test name states the bug it guards against. If one fails, read its
docstring before "fixing" the test.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from microservices.bulkhead import Admission, Bulkhead, BulkheadFullError
from microservices.fallback import FallbackChain, FallbackSource
from microservices.healthcheck import CheckResult, HealthChecker, HealthStatus
from microservices.ratelimiter import RateLimiter
from microservices.timeout import CallTimeoutError, Deadline, DeadlineExceededError, SimulatedDownstream
from tests.helpers import FakeClock

pytestmark = pytest.mark.regression


def test_bulkhead_release_must_hand_the_slot_to_the_oldest_queued_call_not_the_newest() -> None:
    """Bug: popping the queue from the wrong end (LIFO) starves the first caller."""
    bulkhead = Bulkhead("payments", 1, 3)
    for call_id in ("first", "second", "third"):
        bulkhead.acquire(call_id)
    assert bulkhead.release("first") == "second"
    assert bulkhead.release("second") == "third"


def test_bulkhead_execute_must_release_its_slot_when_the_call_fails() -> None:
    """Bug: releasing only on success leaks a slot per failure until the bulkhead is dead."""
    bulkhead = Bulkhead("payments", 1, 0)

    def failing() -> None:
        raise ConnectionError("payments down")

    for _ in range(3):
        with pytest.raises(ConnectionError):
            bulkhead.execute(failing)
    assert bulkhead.execute(lambda: "still usable") == "still usable"


def test_bulkhead_execute_must_not_overtake_queued_calls() -> None:
    """Bug: a synchronous call grabbing a slot while others wait in the queue."""
    bulkhead = Bulkhead("payments", 1, 1)
    bulkhead.acquire("slow")
    assert bulkhead.acquire("waiting") is Admission.QUEUED
    with pytest.raises(BulkheadFullError):
        bulkhead.execute(lambda: "jump the queue")
    assert bulkhead.release("slow") == "waiting"


def test_ratelimiter_must_not_lose_fractional_refill_between_requests() -> None:
    """Bug: refilling whole tokens and moving last_refill to now drops the fraction each time.

    At 1 token/s, requests every 600 ms after the bucket is empty must still
    get a token every second (at 1200 ms), not every 1200 ms of whole refills.
    """
    clock = FakeClock()
    limiter = RateLimiter(1, 1, clock)
    limiter.try_acquire("k")
    clock.now = 600
    assert not limiter.try_acquire("k").allowed
    clock.now = 1000
    assert limiter.try_acquire("k").allowed


def test_ratelimiter_retry_after_must_round_up() -> None:
    """Bug: floor division tells the client to come back 1 ms too early, so it is rejected again."""
    clock = FakeClock()
    limiter = RateLimiter(1, 3, clock)
    limiter.try_acquire("k")
    clock.advance(limiter.try_acquire("k").retry_after_ms)
    assert limiter.try_acquire("k").allowed


def test_ratelimiter_clock_going_backwards_must_not_drain_or_double_refill() -> None:
    """Bug: a negative elapsed time subtracting tokens, or moving last_refill back."""
    clock = FakeClock(10_000)
    limiter = RateLimiter(2, 1, clock)
    limiter.try_acquire("k")
    limiter.try_acquire("k")
    clock.now = 5_000  # NTP stepped the clock back
    assert limiter.try_acquire("k").retry_after_ms == 1000
    clock.now = 10_500  # only 500 ms really passed since 10_000
    assert not limiter.try_acquire("k").allowed


def test_timeout_deadline_must_pass_down_the_remaining_budget_not_the_full_budget() -> None:
    """Bug: giving every downstream call the whole request budget, so the request overruns it."""
    clock = FakeClock()
    deadline = Deadline(clock, 1000)
    deadline.call(SimulatedDownstream(clock, 700, "a"))
    with pytest.raises(CallTimeoutError):
        deadline.call(SimulatedDownstream(clock, 700, "b"))
    assert clock.now == 1000
    with pytest.raises(DeadlineExceededError):
        deadline.call(SimulatedDownstream(clock, 1, "c"))


def test_fallback_must_not_cache_the_default_value() -> None:
    """Bug: caching the default hides real data: after one miss, every later failure serves the default."""
    healthy = [False]
    chain = FallbackChain(lambda user: _engine(user, healthy[0]), lambda: "bestsellers")
    assert chain.get("u1").source is FallbackSource.DEFAULT
    healthy[0] = True
    chain.get("u1")
    healthy[0] = False
    assert chain.get("u1").source is FallbackSource.CACHE


def _engine(user: str, healthy: bool) -> str:
    if not healthy:
        raise ConnectionError("down")
    return f"recs-{user}"


def test_healthcheck_liveness_must_not_depend_on_dependencies() -> None:
    """Bug: liveness running the database check, so a DB outage restarts every pod in a loop."""
    health = HealthChecker(FakeClock(), 0)
    health.register("database", True, lambda: CheckResult.down("connection refused"))
    assert health.readiness().http_status == 503
    assert health.liveness().http_status == 200


def test_healthcheck_cache_must_expire_at_exactly_the_ttl() -> None:
    """Bug: an off-by-one (``<=``) keeps serving a stale result one tick past the TTL."""
    clock, answers = FakeClock(), iter([CheckResult.up(), CheckResult.down("x")])
    health = HealthChecker(clock, 100)
    health.register("database", True, lambda: next(answers))
    health.readiness()
    clock.now = 100
    assert health.readiness().status is HealthStatus.DOWN


@pytest.mark.parametrize("answer", [None, True])
def test_health_check_that_returns_no_result_is_down_not_a_crashed_endpoint(answer: object) -> None:
    """Bug: a check that forgot its ``return``, or returned ``True``, made readiness itself raise AttributeError."""
    health = HealthChecker(FakeClock(), 1000)
    health.register("db", True, lambda: answer)  # type: ignore[arg-type,return-value]
    report = health.readiness()
    assert (report.status, report.http_status) == (HealthStatus.DOWN, 503)
    assert report.components["db"].details == "check returned nothing"
