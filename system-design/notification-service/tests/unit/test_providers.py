"""Unit tests for provider routing: circuit breakers, health, concurrency limits, 429s, failover.

Author: Animesh Kumar Dubey
"""

import pytest

from notifications.channels import Channel, Message, ProviderError
from notifications.clock import FakeClock
from notifications.providers import (
    CLOSED,
    HALF_OPEN,
    OPEN,
    CircuitBreaker,
    ProviderRateLimited,
    ProviderRouter,
    ProviderState,
    RoutedProvider,
    ScriptedProvider,
)

pytestmark = pytest.mark.unit


def msg(n=1, to="+15550100"):
    return Message(f"n{n}", "ana", Channel.SMS, to, None, "code 1")


def test_breaker_opens_on_failure_ratio_then_half_opens_and_closes():
    b = CircuitBreaker(failure_ratio=0.5, window=10, min_calls=4, open_ms=1_000, half_open_probes=2)
    for t in range(3):
        assert b.allow(t)
        b.record_failure(t)
    assert b.state(3) == CLOSED  # 3 calls: below min_calls
    b.allow(4)
    b.record_failure(4)
    assert b.state(5) == OPEN and not b.allow(5) and b.rejected == 1
    assert b.retry_at(5) == 1_004
    assert b.state(1_004) == HALF_OPEN
    assert b.allow(1_004) and b.allow(1_004) and not b.allow(1_004)  # two probes only
    b.record_success(1_100)
    b.record_success(1_101)
    assert b.state(1_101) == CLOSED
    assert [s for _, s in b.transitions] == [OPEN, HALF_OPEN, CLOSED]


def test_failed_probe_reopens_the_breaker():
    b = CircuitBreaker(min_calls=1, window=1, open_ms=100, half_open_probes=1)
    b.allow(0)
    b.record_failure(0)
    assert b.state(100) == HALF_OPEN
    b.allow(100)
    b.record_failure(150)
    assert b.state(151) == OPEN and b.retry_at(151) == 250


def test_mostly_successful_traffic_keeps_the_breaker_closed():
    b = CircuitBreaker(failure_ratio=0.5, window=20, min_calls=10)
    for t in range(100):
        b.allow(t)
        (b.record_failure if t % 3 == 0 else b.record_success)(t)
    assert b.state(100) == CLOSED


def router(**kw):
    return ProviderRouter([ProviderState("a", weight=3, **kw), ProviderState("b", weight=1, **kw)])


def test_weighted_round_robin_follows_weights_and_releases_slots():
    r = router(max_in_flight=100)
    picks = []
    for t in range(8):
        name = r.acquire(t)
        picks.append(name)
        r.release(name, t, "ok")
    assert picks.count("a") == 6 and picks.count("b") == 2
    assert picks[:4] == ["a", "a", "b", "a"]  # smooth: b is interleaved, not last


def test_health_drains_traffic_away_from_a_failing_provider_before_any_breaker():
    r = router(max_in_flight=100)
    for t in range(200):  # a fails every call, b succeeds
        name = r.acquire(t)
        r.release(name, t, "error" if name == "a" else "ok")
    later = [r.acquire(1_000 + t) for t in range(40)]
    # Healthy, a would take 30 of 40 (weight 3:1). Drained to the health floor it takes about 5.
    assert later.count("a") <= 6 and r.providers["a"].health < 0.1


def test_concurrency_limit_and_bulk_share():
    r = ProviderRouter([ProviderState("a", max_in_flight=4, bulk_share=0.5)])
    assert r.acquire(0, bulk=True) == "a" and r.acquire(0, bulk=True) == "a"
    assert r.acquire(0, bulk=True) is None  # bulk may hold at most half of the slots
    assert r.acquire(0) == "a" and r.acquire(0) == "a"  # the rest is kept for transactional
    assert r.acquire(0) is None
    r.release("a", 1, "ok", bulk=True)
    assert r.acquire(1, bulk=True) == "a"


def test_429_cools_the_provider_without_charging_the_breaker():
    b = CircuitBreaker(min_calls=1, window=1)
    r = ProviderRouter([ProviderState("a", breaker=b), ProviderState("b")])
    name = r.acquire(0, only="a")
    r.release(name, 0, "throttled", retry_after_ms=1_000)
    assert b.state(0) == CLOSED
    assert r.acquire(10, only="a") is None and r.acquire(10) == "b"
    assert r.next_change_at(10) == 1_000
    assert r.acquire(1_000, only="a") == "a"


def test_open_breaker_routes_everything_to_the_other_provider():
    r = ProviderRouter([ProviderState("a", weight=10, breaker=CircuitBreaker(min_calls=2, window=2)),
                        ProviderState("b", weight=1)])
    for t in range(2):
        r.release(r.acquire(t, only="a"), t, "error")
    assert all(r.acquire(10 + t) == "b" for t in range(5))
    assert r.snapshot(10)["a"]["breaker"] == OPEN


def test_routed_provider_fails_over_on_errors_and_429():
    clock = FakeClock(0)
    a, b = ScriptedProvider(Channel.SMS, clock, "sms-a"), ScriptedProvider(Channel.SMS, clock, "sms-b")
    routed = RoutedProvider(Channel.SMS, [a, b], ProviderRouter([ProviderState("sms-a", weight=100),
                                                                 ProviderState("sms-b")]), clock)
    a.fail_next(1)
    assert routed.send(msg(1)).startswith("sms-b")
    a.throttle_next(1, retry_after_ms=500)
    assert routed.send(msg(2)).startswith("sms-b")
    assert routed.send(msg(3)).startswith("sms-b")  # sms-a is still cooling down
    clock.advance(500)
    assert routed.send(msg(4)).startswith("sms-a")
    assert routed.routed == {"sms-a": 1, "sms-b": 3} and len(routed.sent) == 4 and routed.attempts == 6


def test_routed_provider_does_not_fail_over_a_permanent_error():
    clock = FakeClock(0)
    a, b = ScriptedProvider(Channel.SMS, clock, "sms-a"), ScriptedProvider(Channel.SMS, clock, "sms-b")
    a.permanent_failures.add("+1000")
    routed = RoutedProvider(Channel.SMS, [a, b], ProviderRouter([ProviderState("sms-a", weight=100),
                                                                 ProviderState("sms-b")]), clock)
    with pytest.raises(ProviderError) as err:
        routed.send(msg(1, to="+1000"))
    assert err.value.permanent and b.attempts == 0


def test_routed_provider_raises_when_every_provider_fails():
    clock = FakeClock(0)
    a, b = ScriptedProvider(Channel.SMS, clock, "sms-a"), ScriptedProvider(Channel.SMS, clock, "sms-b")
    a.always_fail = b.always_fail = True
    routed = RoutedProvider(Channel.SMS, [a, b], ProviderRouter([ProviderState("sms-a"), ProviderState("sms-b")]),
                            clock)
    with pytest.raises(ProviderError) as err:
        routed.send(msg(1))
    assert not err.value.permanent and "sms-a" in str(err.value) and "sms-b" in str(err.value)


def test_rate_limited_error_carries_retry_after():
    err = ProviderRateLimited("429", 2_000)
    assert isinstance(err, ProviderError) and not err.permanent and err.retry_after_ms == 2_000


class TimesOut(ScriptedProvider):
    """Loses the answer of the next ``timeouts`` calls."""

    timeouts = 0

    def send(self, message):
        message_id = super().send(message)
        if self.timeouts:
            self.timeouts -= 1
            raise ProviderError("read timed out", ambiguous=True)
        return message_id


def after_a_timeout():
    """sms-a (nearly all the traffic) has just timed out on message 1; sms-b is healthy."""
    clock = FakeClock(0)
    a, b = TimesOut(Channel.SMS, clock, "sms-a"), TimesOut(Channel.SMS, clock, "sms-b")
    router = ProviderRouter([ProviderState("sms-a", weight=1_000), ProviderState("sms-b")])
    routed = RoutedProvider(Channel.SMS, [a, b], router, clock, reconcile_ms=5_000)
    a.timeouts = 1
    with pytest.raises(ProviderError):
        routed.send(msg(1))
    return clock, a, b, routed


def test_429_after_a_timeout_does_not_fail_over_before_the_window_ends():
    clock, a, b, routed = after_a_timeout()
    clock.advance(1_000)
    a.throttle_next(1, retry_after_ms=60_000)
    with pytest.raises(ProviderRateLimited) as err:
        routed.send(msg(1))
    assert err.value.retry_after_ms == 4_000 and b.attempts == 0  # the end of the window, not a minute
    with pytest.raises(ProviderRateLimited):  # sms-a is still cooling down: wait, but do not go elsewhere
        routed.send(msg(1))
    clock.advance(4_000)
    assert routed.send(msg(1)).startswith("sms-b")


def test_retry_after_the_window_still_prefers_the_provider_that_knows_the_key():
    clock, a, b, routed = after_a_timeout()
    routed.router.providers["sms-b"].weight = 1_000_000  # any other message would go to sms-b
    clock.advance(6_000)
    assert routed.send(msg(1)).startswith("sms-a") and b.attempts == 0
    assert routed.send(msg(2)).startswith("sms-b")


def test_unresolved_timeout_is_forgotten_after_a_minute():
    clock, a, b, routed = after_a_timeout()
    routed.router.providers["sms-b"].weight = 1_000_000
    clock.advance(RoutedProvider.FORGET_MS)
    assert routed.send(msg(1)).startswith("sms-b") and routed._timeouts == {}
