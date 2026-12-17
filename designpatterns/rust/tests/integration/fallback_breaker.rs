//! Fallback chain over the existing retry and circuit breaker lessons, with
//! a health check.
//!
//! The recommendations primary is `retry → circuit breaker → engine`. While
//! the engine is down the breaker opens, the fallback serves each user's last
//! known good list without touching the engine, and readiness reports the
//! open breaker as a non-critical DOWN component (DEGRADED). After the reset
//! timeout one successful trial closes the breaker and fresh results flow.
//!
//! Author: Animesh Kumar Dubey

use std::cell::{Cell, RefCell};
use std::rc::Rc;

use designpatterns::microservices::circuitbreaker::{
    CircuitBreaker, CircuitError, CircuitState, ManualClock,
};
use designpatterns::microservices::fallback::{FallbackChain, FallbackSource};
use designpatterns::microservices::healthcheck::{CheckResult, HealthChecker, HealthStatus};
use designpatterns::microservices::retry::{RecordingSleeper, RetryPolicy};

/// The recommendation engine: switchable, counts real calls.
#[derive(Default)]
struct Engine {
    down: Cell<bool>,
    calls: Cell<u32>,
}

impl Engine {
    fn recommend(&self, user: &str) -> Result<String, String> {
        self.calls.set(self.calls.get() + 1);
        if self.down.get() {
            Err("engine unavailable".into())
        } else {
            Ok(format!("recs-{user}-{}", self.calls.get()))
        }
    }
}

#[test]
fn open_breaker_is_served_by_the_fallback_and_reported_as_degraded() {
    let clock = ManualClock::new(0);
    let engine = Engine::default();
    let breaker = Rc::new(RefCell::new(CircuitBreaker::new(2, 1000, clock.clone())));
    let policy = RetryPolicy::new(2, 10, 2, 10).unwrap();
    let sleeper = RefCell::new(RecordingSleeper::new());

    let primary_breaker = Rc::clone(&breaker);
    let mut chain = FallbackChain::new(|user: &str| {
        policy
            .execute_if(
                &mut *sleeper.borrow_mut(),
                // An open breaker is not worth retrying: it is failing fast on purpose.
                |e: &CircuitError<String>| !matches!(e, CircuitError::Open),
                |_| primary_breaker.borrow_mut().call(|| engine.recommend(user)),
            )
            .map_err(|e| e.last_error.to_string())
    })
    .with_default(|| Ok::<_, String>("bestsellers".to_string()));

    let mut health = HealthChecker::new(clock.clone(), 0);
    let watched = Rc::clone(&breaker);
    health
        .register("recommendations-breaker", false, move || {
            Ok(if watched.borrow().state() == CircuitState::Open {
                CheckResult::down("circuit open")
            } else {
                CheckResult::up("")
            })
        })
        .unwrap();

    let first = chain.get("u1").unwrap();
    assert_eq!(first.source, FallbackSource::Primary);

    engine.down.set(true);
    // Two retried failures trip the breaker; the user still gets their last good list.
    let degraded = chain.get("u1").unwrap();
    assert_eq!(
        (degraded.value.as_str(), degraded.source),
        (first.value.as_str(), FallbackSource::Cache)
    );
    assert_eq!(breaker.borrow().state(), CircuitState::Open);
    assert_eq!(health.readiness().status, HealthStatus::Degraded);

    let calls_when_open = engine.calls.get();
    assert_eq!(chain.get("u1").unwrap().source, FallbackSource::Cache);
    assert_eq!(chain.get("u2").unwrap().source, FallbackSource::Default);
    assert_eq!(
        engine.calls.get(),
        calls_when_open,
        "the breaker kept the engine untouched"
    );

    engine.down.set(false);
    clock.advance(1000);
    let fresh = chain.get("u1").unwrap();
    assert_eq!(fresh.source, FallbackSource::Primary);
    assert_ne!(fresh.value, first.value);
    assert_eq!(health.readiness().status, HealthStatus::Up);
    drop(chain);
    assert_eq!(sleeper.borrow().delays, vec![10]);
}
