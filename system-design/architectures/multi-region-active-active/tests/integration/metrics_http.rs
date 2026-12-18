//! Observability over real HTTP: Prometheus metrics that count what the
//! requests did, bounded labels, request ids, JSON log lines, and a small
//! run of the HTTP load test.
//!
//! Author: Animesh Kumar Dubey

use crate::support::{admin, call, get, header, lesson, metric, put, req, start};
use multi_region_active_active::geo::Strategy;
use multi_region_active_active::http::send;
use multi_region_active_active::loadtest::http_run;

#[test]
fn requests_are_counted_by_op_region_and_outcome() {
    let r = start(lesson(Strategy::Crdt));
    let a = r.addr();
    put(a, "/kv/k?from=europe", "v1"); // put eu-west ok
    get(a, "/kv/k?from=europe"); // get eu-west ok
    get(a, "/kv/missing?from=india"); // get ap-south not_found
    call(a, "POST", "/counters/c/incr?from=us", "", None); // incr us-east ok
    admin(a, "/admin/crash?region=us-east");
    put(a, "/kv/k2?from=us", "v"); // put eu-west ok, after a connect timeout
    put(a, "/kv/k3?from=us&region=us-east", "v"); // pinned: unavailable
    let (s, h, text) = req(a, "GET", "/metrics");
    assert_eq!(s, 200);
    assert!(header(&h, "content-type")
        .unwrap()
        .starts_with("text/plain; version=0.0.4"));
    let m = |s: &str| metric(&text, s);
    assert_eq!(
        m("geo_requests_total{op=\"put\",region=\"eu-west\",outcome=\"ok\"}"),
        2
    );
    assert_eq!(
        m("geo_requests_total{op=\"get\",region=\"eu-west\",outcome=\"ok\"}"),
        1
    );
    assert_eq!(
        m("geo_requests_total{op=\"get\",region=\"ap-south\",outcome=\"not_found\"}"),
        1
    );
    assert_eq!(
        m("geo_requests_total{op=\"incr\",region=\"us-east\",outcome=\"ok\"}"),
        1
    );
    assert_eq!(
        m("geo_requests_total{op=\"put\",region=\"none\",outcome=\"unavailable\"}"),
        1
    );
    // Local vs remote: the failed-over write is remote.
    assert_eq!(m("geo_request_latency_seconds_count{scope=\"local\"}"), 4);
    assert_eq!(m("geo_request_latency_seconds_count{scope=\"remote\"}"), 1);
    assert_eq!(m("geo_region_up{region=\"us-east\"}"), 0);
    assert_eq!(m("geo_region_crashes_total"), 1);
    assert_eq!(m("geo_connect_failures_total"), 2);
    assert_eq!(
        m("geo_http_requests_total{endpoint=\"kv\",status=\"200\"}"),
        3
    );
    assert_eq!(
        m("geo_http_requests_total{endpoint=\"kv\",status=\"404\"}"),
        1
    );
    assert_eq!(
        m("geo_http_requests_total{endpoint=\"kv\",status=\"503\"}"),
        1
    );
    assert_eq!(
        m("geo_http_requests_total{endpoint=\"counters\",status=\"200\"}"),
        1
    );
    assert!(text.contains("# TYPE geo_request_latency_seconds histogram"));
}

#[test]
fn backlog_and_lag_gauges_follow_a_partition() {
    let r = start(lesson(Strategy::Crdt));
    let a = r.addr();
    admin(a, "/admin/partition?isolate=us-east");
    for i in 0..20 {
        put(a, &format!("/kv/k{i}?from=us"), "v");
    }
    admin(a, "/admin/clock/advance?ms=3000");
    let (_, _, text) = req(a, "GET", "/metrics");
    let m = |s: &str| metric(&text, s);
    assert_eq!(m("geo_partitioned"), 1);
    assert_eq!(
        m("geo_replication_backlog_entries{from=\"us-east\",to=\"eu-west\"}"),
        20
    );
    assert_eq!(
        m("geo_replication_backlog_entries{from=\"eu-west\",to=\"us-east\"}"),
        0
    );
    let lag = m("geo_replication_lag_milliseconds{from=\"us-east\",to=\"ap-south\"}");
    assert!((3_000..=3_400).contains(&lag), "{lag}");
    assert!(m("geo_divergent_keys") > 0);
    admin(a, "/admin/heal");
    admin(a, "/admin/clock/advance?ms=2000");
    let (_, _, text) = req(a, "GET", "/metrics");
    let m = |s: &str| metric(&text, s);
    assert_eq!(
        m("geo_replication_backlog_entries{from=\"us-east\",to=\"eu-west\"}"),
        0
    );
    assert_eq!(
        m("geo_replication_lag_milliseconds{from=\"us-east\",to=\"ap-south\"}"),
        0
    );
    assert_eq!(m("geo_divergent_keys"), 0);
    assert!(m("geo_cross_region_bytes_total{from=\"us-east\",to=\"eu-west\"}") > 0);
}

#[test]
fn labels_are_bounded_request_ids_echoed_and_logs_are_json() {
    let r = start(lesson(Strategy::Crdt));
    let a = r.addr();
    for i in 0..30 {
        req(a, "GET", &format!("/random-{i}/x"));
    }
    let (_, h, _) = send(
        a,
        "GET",
        "/kv/k?from=india",
        &[("X-Request-Id", "abc-123")],
        "",
    )
    .unwrap();
    assert_eq!(header(&h, "x-request-id"), Some("abc-123"));
    let (_, h, _) = send(a, "GET", "/health", &[("X-Request-Id", "bad id\u{7f}")], "").unwrap();
    assert!(header(&h, "x-request-id").unwrap().starts_with("req-"));
    let (_, _, text) = req(a, "GET", "/metrics");
    assert_eq!(
        metric(
            &text,
            "geo_http_requests_total{endpoint=\"other\",status=\"404\"}"
        ),
        30
    );
    assert_eq!(text.matches("random-").count(), 0);
    let logs = r.svc.recent_logs();
    let line = logs
        .iter()
        .find(|l| l.contains("abc-123"))
        .expect("log line for the request");
    let v: serde_json::Value = serde_json::from_str(line).unwrap();
    assert_eq!(v["request_id"], "abc-123");
    assert_eq!(v["region"], "ap-south");
    assert_eq!(v["from"], "india");
    assert_eq!(v["status"], 404);
    assert_eq!(v["level"], "info");
}

#[test]
fn a_small_http_load_test_is_correct() {
    let r = http_run(4, 60).expect("run");
    assert!(r.is_correct(), "{r:?}");
    assert_eq!(r.requests, 240);
    assert!(r.session_waits > 0);
    let (s, _) = get(start(lesson(Strategy::Lww)).addr(), "/health");
    assert_eq!(s, 200);
}
