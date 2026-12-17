//! Observability over real HTTP: `/metrics`, `X-Request-Id`, log lines,
//! and the HTTP half of the load test.
//!
//! Author: Animesh Kumar Dubey

use crate::support::{header, ids, start};
use idgen::http::send;
use idgen::loadsim::{http_run, metric_value};

fn metrics(addr: std::net::SocketAddr) -> String {
    let (status, headers, body) = send(addr, "GET", "/metrics", &[], "").unwrap();
    assert_eq!(status, 200);
    assert_eq!(
        header(&headers, "content-type"),
        Some("text/plain; version=0.0.4; charset=utf-8")
    );
    body
}

#[test]
fn metrics_count_what_clients_received() {
    let svc = start(1, 7, 100);
    let a = svc.addr();
    let mut n = 0;
    for _ in 0..5 {
        n += ids(a, "/snowflake?count=1000").len();
    }
    ids(a, "/ulid?count=4");
    ids(a, "/ticket?count=150");
    svc.clock.rewind(10);
    assert_eq!(send(a, "GET", "/snowflake", &[], "").unwrap().0, 503);
    let m = metrics(a);
    let v = |s: &str| metric_value(&m, s).unwrap_or_else(|| panic!("{s} missing in\n{m}"));
    assert_eq!(
        v("idgen_ids_issued_total{scheme=\"snowflake\"}") as usize,
        n
    );
    assert_eq!(v("idgen_ids_issued_total{scheme=\"ulid\"}"), 4);
    assert_eq!(v("idgen_ids_issued_total{scheme=\"ticket\"}"), 150);
    assert_eq!(
        v("idgen_sequence_exhaustion_waits_total"),
        1,
        "5,000 IDs in one ms: one wait"
    );
    assert_eq!(v("idgen_clock_rollback_events_total"), 1);
    assert_eq!(
        v("idgen_requests_total{endpoint=\"snowflake\",status=\"503\"}"),
        1
    );
    assert_eq!(v("idgen_ticket_segment_fetches_total"), 2);
    // 8 requests before this one; the histogram's buckets are cumulative.
    assert_eq!(v("idgen_request_duration_seconds_count"), 8);
    assert_eq!(v("idgen_request_duration_seconds_bucket{le=\"+Inf\"}"), 8);
}

#[test]
fn every_response_has_a_request_id_and_a_log_line() {
    let svc = start(0, 0, 10);
    let (_, h1, _) = send(
        svc.addr(),
        "GET",
        "/uuid/v4",
        &[("X-Request-Id", "trace-42")],
        "",
    )
    .unwrap();
    let (_, h2, _) = send(svc.addr(), "GET", "/nope", &[], "").unwrap();
    assert_eq!(header(&h1, "x-request-id"), Some("trace-42"));
    assert_eq!(header(&h2, "x-request-id"), Some("req-1"));
    let logs = svc.service.recent_logs();
    assert_eq!(logs.len(), 2);
    let first: serde_json::Value = serde_json::from_str(&logs[0]).unwrap();
    assert_eq!(first["request_id"], "trace-42");
    assert_eq!(first["path"], "/uuid/v4");
    assert_eq!(first["status"], 200);
    let second: serde_json::Value = serde_json::from_str(&logs[1]).unwrap();
    assert_eq!(
        (second["level"].as_str(), second["status"].as_u64()),
        (Some("warn"), Some(404))
    );
}

/// The real HTTP half of `make load-test`, smaller: correctness only.
#[test]
fn http_load_run_is_correct() {
    let r = http_run(4, 50, 20).unwrap();
    assert!(r.is_correct(20), "{r:?}");
    assert_eq!((r.requests, r.ids), (200, 4_000));
    assert!(r.p50_us <= r.p95_us && r.p95_us <= r.p99_us);
}
