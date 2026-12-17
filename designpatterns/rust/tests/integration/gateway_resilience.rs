//! Gateway → retry → circuit breaker → flaky backend.
//!
//! The service registered with the gateway wraps every backend call in a
//! circuit breaker, and the breaker call in a retry policy. Two rules connect
//! the layers:
//!
//! * Retry does **not** retry `CircuitError::Open`: the breaker is saying
//!   "don't call", so waiting and asking again in a few milliseconds is waste.
//! * The gateway maps "circuit open" to 503 Service Unavailable and
//!   "backend failed every attempt" to 502 Bad Gateway.
//!
//! Author: Animesh Kumar Dubey

use std::cell::{Cell, RefCell};
use std::rc::Rc;

use designpatterns::microservices::apigateway::{ApiGateway, Request, Response};
use designpatterns::microservices::circuitbreaker::{
    CircuitBreaker, CircuitError, CircuitState, ManualClock,
};
use designpatterns::microservices::retry::RetryPolicy;

/// A backend we can switch between healthy and failing, counting real calls.
#[derive(Clone, Default)]
struct FlakyBackend {
    healthy: Rc<Cell<bool>>,
    calls: Rc<Cell<u32>>,
}

impl FlakyBackend {
    fn get(&self, path: &str) -> Result<String, String> {
        self.calls.set(self.calls.get() + 1);
        if self.healthy.get() {
            Ok(format!("inventory for {path}"))
        } else {
            Err("connection refused".to_string())
        }
    }
}

struct Harness {
    gateway: ApiGateway,
    backend: FlakyBackend,
    clock: ManualClock,
    breaker: Rc<RefCell<CircuitBreaker<ManualClock>>>,
    sleeps: Rc<RefCell<Vec<u64>>>,
}

const RESET_TIMEOUT_MS: u64 = 5_000;

fn harness() -> Harness {
    let backend = FlakyBackend::default();
    let clock = ManualClock::new(0);
    // Threshold 3 and 3 attempts: one fully failed request trips the breaker.
    let breaker = Rc::new(RefCell::new(CircuitBreaker::new(
        3,
        RESET_TIMEOUT_MS,
        clock.clone(),
    )));
    let sleeps = Rc::new(RefCell::new(Vec::new()));
    let policy = RetryPolicy::new(3, 100, 2, 1_000).expect("valid policy");

    let mut gateway = ApiGateway::new();
    gateway.route("/inventory", "inventory-service");
    {
        let backend = backend.clone();
        let breaker = Rc::clone(&breaker);
        let sleeps = Rc::clone(&sleeps);
        gateway.register("inventory-service", move |req: &Request| {
            let mut sleeper = |ms: u64| sleeps.borrow_mut().push(ms);
            let result = policy.execute_if(
                &mut sleeper,
                |e: &CircuitError<String>| !matches!(e, CircuitError::Open),
                |_attempt| breaker.borrow_mut().call(|| backend.get(&req.path)),
            );
            match result {
                Ok(body) => Response::new(200, &body),
                Err(e) if e.last_error == CircuitError::Open => Response::new(503, "circuit open"),
                Err(e) => Response::new(502, &e.to_string()),
            }
        });
    }
    Harness {
        gateway,
        backend,
        clock,
        breaker,
        sleeps,
    }
}

#[test]
fn healthy_backend_answers_through_every_layer() {
    let mut h = harness();
    h.backend.healthy.set(true);
    let res = h.gateway.handle(Request::new("GET", "/inventory/sku-1"));
    assert_eq!(res.status, 200);
    assert_eq!(res.body, "inventory for /inventory/sku-1");
    assert_eq!(res.header("x-request-id"), Some("req-1"));
    assert_eq!(h.backend.calls.get(), 1);
    assert!(h.sleeps.borrow().is_empty());
}

#[test]
fn breaker_opens_then_gateway_answers_503_then_recovers() {
    let mut h = harness();

    // 1. Backend down: retry tries 3 times, each failure counts in the breaker,
    //    and the third one trips it.
    let first = h.gateway.handle(Request::new("GET", "/inventory/1"));
    assert_eq!(first.status, 502);
    assert_eq!(h.backend.calls.get(), 3);
    assert_eq!(*h.sleeps.borrow(), vec![100, 200]);
    assert_eq!(h.breaker.borrow().state(), CircuitState::Open);

    // 2. While open: fail fast with 503, no backend call, no retry sleeps.
    h.clock.advance(RESET_TIMEOUT_MS - 1);
    let second = h.gateway.handle(Request::new("GET", "/inventory/2"));
    assert_eq!(second.status, 503);
    assert_eq!(second.body, "circuit open");
    assert_eq!(
        h.backend.calls.get(),
        3,
        "open breaker must shield the backend"
    );
    assert_eq!(h.sleeps.borrow().len(), 2, "Open is not retried");

    // 3. Backend recovers; after the reset timeout a trial call goes through
    //    and closes the breaker.
    h.backend.healthy.set(true);
    h.clock.advance(1);
    let third = h.gateway.handle(Request::new("GET", "/inventory/3"));
    assert_eq!(third.status, 200);
    assert_eq!(h.breaker.borrow().state(), CircuitState::Closed);
    assert_eq!(h.backend.calls.get(), 4);
    assert_eq!(third.header("x-request-id"), Some("req-3"));
}

#[test]
fn failed_trial_reopens_and_keeps_answering_503() {
    let mut h = harness();
    let _ = h.gateway.handle(Request::new("GET", "/inventory/1"));
    h.clock.advance(RESET_TIMEOUT_MS);
    // Trial fails (backend still down): breaker reopens immediately, and the
    // next retry attempt sees Open and stops.
    let trial = h.gateway.handle(Request::new("GET", "/inventory/1"));
    assert_eq!(trial.status, 503);
    assert_eq!(h.backend.calls.get(), 4);
    assert_eq!(h.breaker.borrow().state(), CircuitState::Open);
}

#[test]
fn unknown_paths_never_reach_the_backend() {
    let mut h = harness();
    let res = h.gateway.handle(Request::new("GET", "/payments"));
    assert_eq!(res.status, 404);
    assert_eq!(h.backend.calls.get(), 0);
}
