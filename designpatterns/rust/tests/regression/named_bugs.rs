//! Named regression tests: one per bug that is easy to reintroduce.
//! The test name is the bug; the comment says how it would creep back in.
//!
//! Author: Animesh Kumar Dubey

use designpatterns::behavioral::command::TextEditor;
use designpatterns::behavioral::observer::EventBus;
use designpatterns::behavioral::state::{Order, OrderStatus};
use designpatterns::creational::prototype::{Document, Prototype};
use designpatterns::microservices::apigateway::{ApiGateway, Request, Response, RouteTable};
use designpatterns::microservices::circuitbreaker::{
    CircuitBreaker, CircuitError, CircuitState, ManualClock,
};
use designpatterns::microservices::outbox::{
    EventStatus, OrderRecord, OutboxEvent, OutboxRelay, OutboxStore, PublishError,
};
use designpatterns::microservices::retry::{RecordingSleeper, RetryPolicy};
use designpatterns::microservices::saga::Saga;
use designpatterns::structural::proxy::{CachingProxy, DataService, SlowDataService};

/// Bug: matching with a bare `path.starts_with(prefix)` routes `/usersx`
/// and `/users-archive` to the `/users` service.
#[test]
fn gateway_prefix_must_not_match_inside_a_path_segment() {
    let mut routes = RouteTable::new();
    routes.add("/users", "user-service");
    assert_eq!(routes.resolve("/usersx"), None);
    assert_eq!(routes.resolve("/users-archive/1"), None);
    assert_eq!(routes.resolve("/users/1"), Some("user-service"));
}

/// Bug: computing `base * multiplier.pow(i)` without checked arithmetic
/// panics (debug) or wraps to a tiny delay (release) after enough retries.
#[test]
fn retry_backoff_does_not_overflow_on_many_attempts() {
    let policy = RetryPolicy::new(80, 1_000, 10, 30_000).unwrap();
    let mut sleeper = RecordingSleeper::new();
    let result = policy.execute(&mut sleeper, |_| Err::<(), _>("still down"));
    assert_eq!(result.unwrap_err().attempts, 80);
    assert_eq!(sleeper.delays.len(), 79);
    assert!(sleeper.delays[3..].iter().all(|&d| d == 30_000));
}

/// Bug: sleeping after the final failed attempt delays the error for nothing.
#[test]
fn retry_does_not_sleep_after_the_last_attempt() {
    let policy = RetryPolicy::new(2, 50, 2, 1_000).unwrap();
    let mut sleeper = RecordingSleeper::new();
    let _ = policy.execute(&mut sleeper, |_| Err::<(), _>(()));
    assert_eq!(sleeper.delays, vec![50]);
}

/// Bug: a failed HALF_OPEN trial reopens the breaker but keeps the *old*
/// `opened_at`, so the very next call is let through again.
#[test]
fn half_open_failure_restarts_the_reset_timer() {
    let clock = ManualClock::new(0);
    let mut breaker = CircuitBreaker::new(1, 100, clock.clone());
    let _ = breaker.call(|| Err::<(), _>(()));
    clock.set(100);
    let _ = breaker.call(|| Err::<(), _>(()));
    assert_eq!(breaker.state(), CircuitState::Open);
    clock.set(150);
    assert_eq!(breaker.call(|| Ok::<_, ()>(())), Err(CircuitError::Open));
}

/// Bug: forgetting `redo_stack.clear()` on a new command lets "redo" resurrect
/// text that belongs to an abandoned branch of history.
#[test]
fn new_command_after_undo_clears_redo() {
    let mut editor = TextEditor::new();
    editor.append("draft");
    editor.undo();
    editor.append("final");
    assert!(!editor.redo());
    assert_eq!(editor.text(), "final");
}

/// Bug: deleting by *bytes* splits multi-byte UTF-8 characters (and String
/// methods then panic), or undo restores the wrong number of bytes.
#[test]
fn delete_and_undo_are_utf8_safe() {
    let mut editor = TextEditor::new();
    editor.append("naïve 🚀");
    editor.delete(3);
    assert_eq!(editor.text(), "naïv");
    editor.undo();
    assert_eq!(editor.text(), "naïve 🚀");
}

/// Bug: assigning the next state before checking the transition leaves the
/// order in a broken state after an invalid event.
#[test]
fn invalid_event_leaves_order_state_unchanged() {
    let mut order = Order::new();
    order.pay().unwrap();
    assert!(order.deliver().is_err());
    assert!(order.handle("teleport").is_err());
    assert_eq!(order.status(), OrderStatus::Paid);
    assert_eq!(order.ship(), Ok(OrderStatus::Shipped));
}

/// Bug: compensating the failed step too (it never happened) or compensating
/// in forward order instead of reverse.
#[test]
fn saga_does_not_compensate_the_failed_step() {
    let outcome = Saga::new()
        .step("a", || Ok(()), || {})
        .step("b", || Ok(()), || {})
        .step("c", || Err("x".into()), || panic!("c must not be undone"))
        .run();
    assert_eq!(
        outcome.log,
        vec!["do:a", "do:b", "fail:c", "undo:b", "undo:a"]
    );
}

/// Bug: marking an event sent *before* publishing (or regardless of the
/// result) silently drops it when the broker is down.
#[test]
fn outbox_publish_failure_keeps_event_pending() {
    let mut store = OutboxStore::new();
    let id = store
        .place_order(OrderRecord::new("o1", "ann", 10))
        .unwrap();
    let mut relay = OutboxRelay::new();
    relay.run_once(&mut store, &mut |_: &OutboxEvent| {
        Err(PublishError("down".into()))
    });
    assert_eq!(store.event_status(id), Some(EventStatus::Pending));
    assert_eq!(relay.total_published(), 0);
}

/// Bug: `#[derive(Clone)]` on a struct holding `Rc<RefCell<_>>` is shallow, so
/// a "copy" of a prototype silently edits the original.
#[test]
fn prototype_deep_clone_does_not_share_rc_state() {
    let original = Document::new("Spec", "Serif", 12);
    let copy = original.deep_clone();
    copy.set_font("Mono");
    assert_eq!(original.font(), "Serif");
}

/// Bug: caching `Err(NotFound)` hides records created after the first miss.
#[test]
fn caching_proxy_does_not_cache_errors() {
    let mut proxy = CachingProxy::new(SlowDataService::new(&[]));
    assert!(proxy.fetch("k").is_err());
    proxy.inner_mut().update("k", "v");
    assert_eq!(proxy.fetch("k").unwrap(), "v");
}

/// Bug: re-subscribing appends a second copy, so the subscriber gets every
/// message twice and one unsubscribe is not enough.
#[test]
fn duplicate_subscribe_does_not_double_deliver() {
    let mut bus: EventBus = EventBus::new();
    bus.subscribe("a", "t");
    bus.subscribe("a", "t");
    assert_eq!(bus.publish("t", &"m".to_string()), vec!["a:m"]);
    bus.unsubscribe("a", "t");
    assert!(bus.publish("t", &"m".to_string()).is_empty());
}

/// An empty `x-request-id` was kept, so the request had no id to trace it by.
#[test]
fn gateway_replaces_an_empty_request_id() {
    let mut gateway = ApiGateway::new();
    gateway.route("/", "any");
    gateway.register("any", |r: &Request| {
        Response::new(200, r.header("x-request-id").unwrap_or("missing"))
    });
    let response = gateway.handle(Request::new("GET", "/").with_header("x-request-id", ""));
    assert_eq!(response.body, "req-1");
    assert_eq!(response.header("x-request-id"), Some("req-1"));
}
