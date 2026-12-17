//! Named regressions for the deployment patterns. The test name is the bug;
//! the comment says how it would creep back in.
//!
//! Author: Animesh Kumar Dubey

use std::cell::{Cell, RefCell};
use std::rc::Rc;

use designpatterns::microservices::apigateway::{Request, Response};
use designpatterns::microservices::bluegreen::{BlueGreenDeployment, DeploymentError, GREEN};
use designpatterns::microservices::canary::{
    fnv1a32, stable_bucket, CanaryRelease, CanaryState, CANARY,
};
use designpatterns::microservices::featureflags::{
    EvaluationContext, FeatureFlags, FlagDefinition, Reason,
};
use designpatterns::microservices::sidecar::{Sidecar, SidecarConfig};
use designpatterns::microservices::stranglerfig::{StranglerRouter, LEGACY};

fn ok(_: &Request) -> Response {
    Response::new(200, "ok")
}

/// Bug: retrying every failed request repeats non-idempotent writes (two orders).
#[test]
fn sidecar_must_not_retry_a_post() {
    let calls = Rc::new(Cell::new(0));
    let c = Rc::clone(&calls);
    let mut s = Sidecar::new(
        move |_: &Request| {
            c.set(c.get() + 1);
            Response::new(503, "busy")
        },
        SidecarConfig::new("t", true),
    );
    s.handle(&Request::new("POST", "/orders"));
    assert_eq!(calls.get(), 1);
}

/// Bug: counting attempts instead of requests inflates traffic and error rates.
#[test]
fn sidecar_counts_a_retried_request_once() {
    let statuses = RefCell::new(vec![200, 500]);
    let mut s = Sidecar::new(
        move |_: &Request| Response::new(statuses.borrow_mut().pop().unwrap(), ""),
        SidecarConfig::default(),
    );
    s.handle(&Request::new("GET", "/orders"));
    let m = &s.metrics()[0];
    assert_eq!((m.count, m.errors), (1, 0));
}

/// Bug: looking the id up with the exact key misses a client's
/// `X-Request-Id` inserted directly into the map, and forwards two ids.
#[test]
fn sidecar_mixed_case_client_request_id_is_kept_not_duplicated() {
    let seen = Rc::new(RefCell::new(Vec::new()));
    let s2 = Rc::clone(&seen);
    let mut s = Sidecar::new(
        move |r: &Request| {
            s2.borrow_mut().push(r.headers.clone());
            Response::new(200, "")
        },
        SidecarConfig::default(),
    );
    let mut req = Request::new("GET", "/");
    req.headers
        .insert("X-Request-Id".to_string(), "trace-1".to_string());
    s.handle(&req);
    let headers = &seen.borrow()[0];
    assert_eq!(headers.len(), 1);
    assert_eq!(
        headers.get("x-request-id").map(String::as_str),
        Some("trace-1")
    );
}

/// Bug: shadowing a POST makes the modern service perform the write a second time.
#[test]
fn strangler_shadow_must_not_duplicate_writes() {
    let calls = Rc::new(Cell::new(0));
    let c = Rc::clone(&calls);
    let mut r = StranglerRouter::new(ok, move |req: &Request| {
        c.set(c.get() + 1);
        ok(req)
    });
    r.shadow("/orders").unwrap();
    r.handle(&Request::new("POST", "/orders"));
    assert_eq!(calls.get(), 0);
}

/// Bug: a bare `starts_with("/orders")` migrates `/ordersx` by accident.
#[test]
fn strangler_prefix_must_not_match_inside_a_path_segment() {
    let mut r = StranglerRouter::new(ok, ok);
    r.migrate("/orders").unwrap();
    assert_eq!(r.route("/ordersx"), LEGACY);
}

/// Bug: rolling back onto an environment that was redeployed serves an untested version.
#[test]
fn bluegreen_deploy_after_switch_clears_the_rollback_target() {
    let mut bg = BlueGreenDeployment::new("v1", |_: &Request| Response::new(200, "v1"));
    bg.deploy("v2", |_: &Request| Response::new(200, "v2"))
        .unwrap();
    bg.switch_over().unwrap();
    bg.deploy("v3-broken", |_: &Request| Response::new(500, "v3"))
        .unwrap();
    assert_eq!(bg.rollback(), Err(DeploymentError::NoRollbackTarget));
    assert_eq!(bg.handle(&Request::new("GET", "/")).body, "v2");
}

/// Bug: setting the in-progress flag before the health check blocks every later deploy.
#[test]
fn bluegreen_failed_health_check_does_not_leave_a_switch_in_progress() {
    let mut bg = BlueGreenDeployment::new("v1", ok);
    bg.deploy("v2", |_: &Request| Response::new(503, "starting"))
        .unwrap();
    assert!(bg.begin_switch().is_err());
    assert!(!bg.is_switching());
    assert_eq!(bg.deploy("v2.1", ok), Ok(GREEN));
}

/// Bug: using >= instead of > rolls back a canary that is exactly within budget.
#[test]
fn canary_rate_exactly_at_the_threshold_does_not_roll_back() {
    let mut r = CanaryRelease::new(ok, ok, 100, 10).unwrap();
    r.promote().unwrap();
    for i in 0..10 {
        r.record(CANARY, i != 0).unwrap(); // 1 error in 10 = exactly 100 per mille
    }
    assert_eq!(r.state(), CanaryState::Running);
}

/// Bug: hashing `char`s (code points) instead of UTF-8 bytes gives other
/// languages' byte-based hashes a different bucket.
#[test]
fn canary_hash_uses_utf8_bytes_not_chars() {
    assert_eq!(fnv1a32("zoë"), 1_125_401_212);
    assert_eq!(stable_bucket("日本"), 21);
}

/// Bug: multiplying with `*` panics on overflow in debug builds (every
/// non-trivial key overflows 32 bits).
#[test]
fn canary_hash_wraps_instead_of_overflowing() {
    assert_eq!(fnv1a32("user-42"), 39_875_499);
    assert_eq!(stable_bucket("user-42"), 99);
}

/// Bug: carrying errors from 1 % into 5 % rolls back a fixed canary for old failures.
#[test]
fn canary_stage_metrics_reset_on_promote() {
    let mut r = CanaryRelease::new(ok, ok, 500, 2).unwrap();
    r.promote().unwrap();
    r.record(CANARY, false).unwrap();
    r.promote().unwrap();
    r.record(CANARY, true).unwrap();
    r.record(CANARY, true).unwrap();
    assert_eq!(r.state(), CanaryState::Running);
    assert_eq!(r.stage_metrics().errors, 0);
}

/// Bug: bucketing by user id alone gives every 30 % flag the very same 30 % of users.
#[test]
fn flags_rollout_bucket_includes_the_flag_name() {
    let mut flags = FeatureFlags::new();
    for name in ["new-checkout", "dark-mode"] {
        flags
            .define(FlagDefinition {
                rollout_percent: 30,
                ..FlagDefinition::new(name)
            })
            .unwrap();
    }
    let picks = |flag: &str| -> Vec<bool> {
        (1..=12)
            .map(|i| flags.is_enabled(flag, &EvaluationContext::new(&format!("user-{i}")), false))
            .collect()
    };
    assert_ne!(picks("new-checkout"), picks("dark-mode"));
}

/// Bug: an empty user id hashes to one fixed bucket, so all anonymous traffic flips together.
#[test]
fn flags_anonymous_user_is_never_in_a_rollout_or_list() {
    let mut flags = FeatureFlags::new();
    flags
        .define(FlagDefinition {
            allowlist: vec![String::new()],
            rollout_percent: 100,
            ..FlagDefinition::new("search")
        })
        .unwrap();
    let e = flags.evaluate("search", &EvaluationContext::default(), true);
    assert_eq!(e.reason, Reason::Default);
}
