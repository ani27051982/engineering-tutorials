//! Observability over real HTTP: Prometheus metrics per level, request ids,
//! JSON log lines, and a small run of the HTTP load test.
//!
//! Author: Animesh Kumar Dubey

use crate::support::{header, metric, read, req, req_body, start, test_config, write};
use multi_level_cache::http::send;
use multi_level_cache::loadtest::http_run;

#[test]
fn metrics_count_what_every_level_did() {
    let r = start(test_config());
    let addr = r.addr();
    read(addr, 1, 0); // db
    read(addr, 1, 0); // l1
    read(addr, 1, 1); // l2
    req(addr, "GET", "/items/9000001?instance=0"); // db (negative)
    req(addr, "GET", "/items/9000001?instance=1"); // l2 (negative)
    write(addr, 1, 0, "v2");
    let (s, h, text) = req(addr, "GET", "/metrics");
    assert_eq!(s, 200);
    assert!(header(&h, "content-type")
        .unwrap()
        .starts_with("text/plain; version=0.0.4"));
    assert_eq!(metric(&text, "mlc_reads_total{source=\"l1\"}"), 1);
    assert_eq!(metric(&text, "mlc_reads_total{source=\"l2\"}"), 2);
    assert_eq!(metric(&text, "mlc_reads_total{source=\"db\"}"), 2);
    assert_eq!(metric(&text, "mlc_db_queries_total"), 2);
    assert_eq!(metric(&text, "mlc_db_writes_total"), 1);
    assert_eq!(
        metric(&text, "mlc_lookups_total{level=\"l1\",result=\"hit\"}"),
        1
    );
    assert_eq!(
        metric(&text, "mlc_lookups_total{level=\"l2\",result=\"hit\"}"),
        1
    );
    assert_eq!(
        metric(
            &text,
            "mlc_lookups_total{level=\"l2\",result=\"negative_hit\"}"
        ),
        1
    );
    assert_eq!(
        metric(&text, "mlc_lookups_total{level=\"l2\",result=\"miss\"}"),
        2
    );
    assert_eq!(
        metric(
            &text,
            "mlc_http_requests_total{endpoint=\"items\",status=\"200\"}"
        ),
        4,
        "3 reads and 1 write"
    );
    assert_eq!(
        metric(
            &text,
            "mlc_http_requests_total{endpoint=\"items\",status=\"404\"}"
        ),
        2
    );
    let l2_requests: u64 = (0..3)
        .map(|n| metric(&text, &format!("mlc_l2_requests_total{{node=\"{n}\"}}")))
        .sum();
    assert_eq!(l2_requests, r.svc.fleet().l2().total_requests());
    assert!(text.contains("# TYPE mlc_request_duration_seconds histogram"));
    assert!(
        text.contains("mlc_request_duration_seconds_bucket{le=\"+Inf\"} 6"),
        "{text}"
    );
    for i in 0..4 {
        assert!(text.contains(&format!("mlc_l1_memory_bytes{{instance=\"{i}\"}}")));
    }
}

#[test]
fn request_ids_and_json_log_lines() {
    let r = start(test_config());
    let addr = r.addr();
    let (_, h, _) = send(
        addr,
        "GET",
        "/items/5?instance=1",
        &[("X-Request-Id", "abc-123")],
        "",
    )
    .expect("request");
    assert_eq!(header(&h, "x-request-id"), Some("abc-123"));
    // An unsafe id is replaced, not echoed.
    let (_, h, _) = send(addr, "GET", "/health", &[("X-Request-Id", "bad id\"{")], "").unwrap();
    assert!(header(&h, "x-request-id").unwrap().starts_with("req-"));
    let logs = r.svc.recent_logs();
    let line: serde_json::Value = logs
        .iter()
        .map(|l| serde_json::from_str::<serde_json::Value>(l).expect("every log line is JSON"))
        .find(|v| v["request_id"] == "abc-123")
        .expect("a line for the request");
    assert_eq!(line["path"], "/items/5");
    assert_eq!(line["instance"], "1");
    assert_eq!(line["source"], "db");
    assert_eq!(line["status"], 200);
    assert_eq!(line["level"], "info");
}

/// Random paths must not create new metric series (unbounded labels).
#[test]
fn random_paths_share_one_endpoint_label() {
    let r = start(test_config());
    let addr = r.addr();
    for i in 0..50 {
        req(addr, "GET", &format!("/random/{i}"));
    }
    let (_, text) = req_body(addr, "GET", "/metrics", "");
    assert_eq!(
        metric(
            &text,
            "mlc_http_requests_total{endpoint=\"other\",status=\"404\"}"
        ),
        50
    );
    assert!(!text.contains("random"));
}

#[test]
fn a_small_http_load_test_is_correct() {
    let run = http_run(4, 100).expect("run");
    assert_eq!(run.requests, 400);
    assert!(run.is_correct(), "{run:?}");
    assert!(run.metrics_reads[0] > 0, "some reads come from L1");
}
