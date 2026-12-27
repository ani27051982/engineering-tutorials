//! Named regressions for the resilience lessons. The test name is the bug;
//! the comment says how it would creep back in.
//!
//! Author: Animesh Kumar Dubey

use std::cell::Cell;
use std::panic::{catch_unwind, AssertUnwindSafe};

use designpatterns::microservices::bulkhead::{Admission, Bulkhead, BulkheadError};
use designpatterns::microservices::circuitbreaker::{CircuitBreaker, CircuitError, CircuitState};
use designpatterns::microservices::fallback::{FallbackChain, FallbackSource};
use designpatterns::microservices::healthcheck::{CheckResult, HealthChecker, HealthStatus};
use designpatterns::microservices::ratelimiter::{RateLimiter, MAX_LIMIT};
use designpatterns::microservices::retry::RetryPolicy;
use designpatterns::microservices::timeout::{
    Clock, Deadline, ManualClock, SimulatedDownstream, TimeoutError,
};

/// Bug: popping the queue from the wrong end (LIFO) starves the first caller.
#[test]
fn bulkhead_release_must_hand_the_slot_to_the_oldest_queued_call() {
    let mut b = Bulkhead::new("payments", 1, 3).unwrap();
    for id in ["first", "second", "third"] {
        b.acquire(id).unwrap();
    }
    assert_eq!(b.release("first"), Ok(Some("second".into())));
    assert_eq!(b.release("second"), Ok(Some("third".into())));
}

/// Bug: releasing only on success leaks one slot per failure until the
/// bulkhead rejects everything.
#[test]
fn bulkhead_execute_must_release_its_slot_when_the_call_fails() {
    let mut b = Bulkhead::new("payments", 1, 0).unwrap();
    for _ in 0..3 {
        assert_eq!(
            b.execute(|| Err::<(), _>("payments down")),
            Ok(Err("payments down"))
        );
    }
    assert_eq!(
        b.execute(|| Ok::<_, ()>("still usable")),
        Ok(Ok("still usable"))
    );
}

/// Bug: a synchronous call grabbing a slot while others wait in the queue.
#[test]
fn bulkhead_execute_must_not_overtake_queued_calls() {
    let mut b = Bulkhead::new("payments", 1, 1).unwrap();
    b.acquire("slow").unwrap();
    assert_eq!(b.acquire("waiting"), Ok(Admission::Queued));
    assert!(matches!(
        b.execute(|| Ok::<_, ()>("jump the queue")),
        Err(BulkheadError::Full { .. })
    ));
    assert_eq!(b.release("slow"), Ok(Some("waiting".into())));
}

/// Bug: refilling whole tokens and moving last_refill to now drops the
/// fraction on every request.
#[test]
fn ratelimiter_must_not_lose_fractional_refill_between_requests() {
    let clock = ManualClock::new(0);
    let mut l = RateLimiter::new(1, 1, clock.clone()).unwrap();
    l.try_acquire("k").unwrap();
    clock.set(600);
    assert!(!l.try_acquire("k").unwrap().allowed);
    clock.set(1000);
    assert!(l.try_acquire("k").unwrap().allowed);
}

/// Bug: floor division tells the client to come back 1 ms too early.
#[test]
fn ratelimiter_retry_after_must_round_up() {
    let clock = ManualClock::new(0);
    let mut l = RateLimiter::new(1, 3, clock.clone()).unwrap();
    l.try_acquire("k").unwrap();
    clock.advance(l.try_acquire("k").unwrap().retry_after_ms);
    assert!(l.try_acquire("k").unwrap().allowed);
}

/// Bug: a clock stepping back subtracting tokens (or, with unsigned maths,
/// wrapping to a huge refill), or moving last_refill back.
#[test]
fn ratelimiter_clock_going_backwards_must_not_drain_or_double_refill() {
    let clock = ManualClock::new(10_000);
    let mut l = RateLimiter::new(2, 1, clock.clone()).unwrap();
    l.try_acquire("k").unwrap();
    l.try_acquire("k").unwrap();
    clock.set(5_000);
    assert_eq!(l.try_acquire("k").unwrap().retry_after_ms, 1000);
    clock.set(10_500);
    assert!(!l.try_acquire("k").unwrap().allowed);
}

/// Bug: giving every downstream call the whole request budget, so the
/// request overruns it.
#[test]
fn timeout_deadline_must_pass_down_the_remaining_budget_not_the_full_budget() {
    let clock = ManualClock::new(0);
    let deadline = Deadline::new(clock.clone(), 1000);
    let a = SimulatedDownstream::new(clock.clone(), 700, "a");
    assert_eq!(deadline.call(|t| a.call(t), None), Ok("a"));
    let b = SimulatedDownstream::new(clock.clone(), 700, "b");
    assert_eq!(
        deadline.call(|t| b.call(t), None),
        Err(TimeoutError::CallTimeout { timeout_ms: 300 })
    );
    assert_eq!(clock.now_ms(), 1000);
    assert_eq!(
        deadline.call(|t| b.call(t), None),
        Err(TimeoutError::DeadlineExceeded)
    );
}

/// Bug: caching the default hides real data: after one miss every later
/// failure would serve the default instead of the last good value.
#[test]
fn fallback_must_not_cache_the_default_value() {
    let healthy = Cell::new(false);
    let mut chain = FallbackChain::new(|user: &str| {
        if healthy.get() {
            Ok(format!("recs-{user}"))
        } else {
            Err("down")
        }
    })
    .with_default(|| Ok::<_, &str>("bestsellers".to_string()));
    assert_eq!(chain.get("u1").unwrap().source, FallbackSource::Default);
    healthy.set(true);
    chain.get("u1").unwrap();
    healthy.set(false);
    assert_eq!(chain.get("u1").unwrap().source, FallbackSource::Cache);
}

/// Bug: liveness running the database check, so a database outage restarts
/// every instance in a loop.
#[test]
fn healthcheck_liveness_must_not_depend_on_dependencies() {
    let mut h = HealthChecker::new(ManualClock::new(0), 0);
    h.register("database", true, || {
        Ok(CheckResult::down("connection refused"))
    })
    .unwrap();
    assert_eq!(h.readiness().http_status, 503);
    assert_eq!(h.liveness().http_status, 200);
}

/// Bug: an off-by-one (`<=`) serves a stale result one tick past the TTL.
#[test]
fn healthcheck_cache_must_expire_at_exactly_the_ttl() {
    let clock = ManualClock::new(0);
    let calls = Cell::new(0);
    let mut h = HealthChecker::new(clock.clone(), 100);
    h.register("database", true, || {
        calls.set(calls.get() + 1);
        Ok(if calls.get() == 1 {
            CheckResult::up("")
        } else {
            CheckResult::down("x")
        })
    })
    .unwrap();
    h.readiness();
    clock.set(100);
    assert_eq!(h.readiness().status, HealthStatus::Down);
}

/// Bug: `capacity * 1000` overflowed for a huge "unlimited" capacity: a panic
/// in a debug build, a limiter that rejects everything in a release build.
#[test]
fn ratelimiter_rejects_limits_it_cannot_count() {
    let clock = ManualClock::new(0);
    assert!(RateLimiter::new(u64::MAX, 1, clock.clone()).is_err());
    let mut limiter = RateLimiter::new(1, 1, clock).unwrap();
    assert!(limiter.set_override("k", u64::MAX, 1).is_err());
    limiter.set_override("k", MAX_LIMIT, MAX_LIMIT).unwrap();
    assert_eq!(limiter.try_acquire("k").unwrap().remaining, MAX_LIMIT - 1);
}

/// Bug: `0 * 2^64` counted as an overflow, so a policy without a pause slept
/// for `max_delay_ms` once enough attempts had failed.
#[test]
fn retry_without_a_base_delay_never_waits() {
    let policy = RetryPolicy::new(100, 0, 2, 60_000).unwrap();
    assert!((0..100).all(|i| policy.delay_for(i) == 0));
}

/// Bug: a panic in the operation skipped the release, so a server that catches
/// panics per request lost one slot each time.
#[test]
fn bulkhead_execute_must_release_its_slot_when_the_call_panics() {
    let mut b = Bulkhead::new("payments", 1, 0).unwrap();
    let crash = catch_unwind(AssertUnwindSafe(|| {
        b.execute(|| -> Result<(), ()> { panic!("boom") })
    }));
    assert!(crash.is_err());
    assert_eq!(b.active_count(), 0);
}

/// A breaker with a threshold of 1 that opened at t=0.
fn open_breaker(clock: &ManualClock) -> CircuitBreaker<ManualClock> {
    let mut b = CircuitBreaker::new(1, 100, clock.clone());
    assert_eq!(
        b.call(|| Err::<(), _>("down")),
        Err(CircuitError::Inner("down"))
    );
    b
}

/// Bug: `allow_request` said yes to every caller while the breaker was half
/// open, so a burst hit the service that was just recovering.
#[test]
fn circuit_breaker_must_allow_only_one_trial() {
    let clock = ManualClock::new(0);
    let mut b = open_breaker(&clock);
    clock.set(100);
    let trial = b.allow_request().unwrap();
    assert_eq!(b.allow_request(), None);
    b.record_failure(trial);
    clock.set(199);
    assert_eq!(b.allow_request(), None);
    clock.set(200);
    assert!(b.allow_request().is_some());
}

/// Bug: the late outcome of a call from before the breaker opened closed it,
/// or moved its timeout.
#[test]
fn circuit_breaker_must_ignore_outcomes_from_an_earlier_state() {
    let clock = ManualClock::new(0);
    let mut b = CircuitBreaker::new(1, 100, clock.clone());
    let slow_success = b.allow_request().unwrap();
    let slow_failure = b.allow_request().unwrap();
    let failure = b.allow_request().unwrap();
    b.record_failure(failure); // OPEN at t=0
    clock.set(60);
    b.record_success(slow_success);
    assert_eq!(b.state(), CircuitState::Open);
    b.record_failure(slow_failure);
    clock.set(100);
    assert_eq!(b.call(|| Ok::<_, ()>("ok")), Ok("ok"));
}

/// Bug to avoid: a panicking trial that never reports back would leave the
/// breaker half open, and every later call rejected.
#[test]
fn circuit_breaker_must_reopen_when_the_trial_panics() {
    let clock = ManualClock::new(0);
    let mut b = open_breaker(&clock);
    clock.set(100);
    let crash = catch_unwind(AssertUnwindSafe(|| {
        b.call(|| -> Result<(), ()> { panic!("boom") })
    }));
    assert!(crash.is_err());
    assert_eq!(b.state(), CircuitState::Open);
    clock.set(200);
    assert_eq!(b.call(|| Ok::<_, ()>("ok")), Ok("ok"));
}
