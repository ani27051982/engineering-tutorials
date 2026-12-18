//! Metrics, request ids, logs and a small HTTP load run.
//!
//! Author: Animesh Kumar Dubey

use crate::support::*;
use elevator_system::loadtest::{http_run, HttpRunConfig};

#[test]
fn metrics_are_prometheus_text_and_count_what_happened() {
    let r = start();
    advance(&r, 1.0);
    request(&r, "m1", 0, 10);
    request(&r, "m1", 0, 10);
    until_all_arrived(&r, 300.0);
    let (s, h, m) = call(&r, "GET", "/metrics", &[], "");
    assert_eq!(s, 200);
    assert!(h
        .iter()
        .any(|(k, v)| k == "content-type" && v.starts_with("text/plain")));
    for line in [
        "elevator_passengers_delivered_total 1",
        "elevator_destination_requests_total{result=\"new\"} 1",
        "elevator_destination_requests_total{result=\"duplicate\"} 1",
        "elevator_wait_seconds_count 1",
        "elevator_leader_fencing_token 1",
        "elevator_invariant_violations_total 0",
        "elevator_mode 0",
        "elevator_car_state{car=\"A\"} ",
        "elevator_http_requests_total{endpoint=\"destination-requests\",status=\"202\"} 1",
    ] {
        assert!(m.contains(line), "missing {line:?} in\n{m}");
    }
    for l in m.lines().filter(|l| !l.starts_with('#') && !l.is_empty()) {
        let v = l.rsplit(' ').next().unwrap();
        assert!(v.parse::<f64>().is_ok(), "bad sample line {l:?}");
    }
}

#[test]
fn every_response_has_a_request_id_and_a_json_log_line() {
    let r = start();
    let (_, h, _) = call(&r, "GET", "/health", &[("X-Request-Id", "trace-123")], "");
    assert!(h
        .iter()
        .any(|(k, v)| k == "x-request-id" && v == "trace-123"));
    let (_, h, _) = call(&r, "GET", "/health", &[], "");
    let generated = h
        .iter()
        .find(|(k, _)| k == "x-request-id")
        .map(|(_, v)| v.clone())
        .unwrap();
    assert!(generated.starts_with("req-"));
    let logs = r.service.recent_logs();
    let line = logs
        .iter()
        .find(|l| l.contains("trace-123"))
        .expect("logged");
    let v: serde_json::Value = serde_json::from_str(line).unwrap();
    assert_eq!(v["msg"], "request");
    assert_eq!(v["path"], "/health");
    assert_eq!(v["status"], 200);
    assert!(logs
        .iter()
        .all(|l| serde_json::from_str::<serde_json::Value>(l).is_ok()));
}

#[test]
fn a_small_http_load_run_serves_every_request_exactly_once() {
    let cfg = HttpRunConfig {
        clients: 4,
        requests_per_client: 15,
        crash_after: 20,
        breakdown_after: 35,
        ..HttpRunConfig::default()
    };
    let r = http_run(&cfg).unwrap_or_else(|e| panic!("{e}"));
    assert_eq!(r.requests, 60);
    assert_eq!(r.failovers, 1);
}
