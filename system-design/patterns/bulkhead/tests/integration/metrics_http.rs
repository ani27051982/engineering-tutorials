//! `GET /metrics`, request ids and log lines over real HTTP, and a short
//! real load run.
//!
//! Author: Animesh Kumar Dubey

use crate::support::{get_json, header, req, start, test_config, wait_pool};
use bulkhead::http::send;
use bulkhead::loadtest::{http_run, metric_sum};
use std::thread;

#[test]
fn metrics_show_pool_occupancy_while_a_dependency_hangs() {
    let r = start(test_config());
    let addr = r.addr();
    req(addr, "POST", "/admin/hold?dep=c");
    let callers: Vec<_> = (0..5)
        .map(|i| thread::spawn(move || get_json(addr, &format!("/call/c?tenant=t{i}")).0))
        .collect();
    wait_pool(addr, "c", |p| p["in_flight"] == 4 && p["waiting"] == 1);
    let (s, h, text) = req(addr, "GET", "/metrics");
    assert_eq!(s, 200);
    assert!(header(&h, "content-type")
        .unwrap()
        .starts_with("text/plain; version=0.0.4"));
    for line in [
        "# TYPE bulkhead_pool_in_flight gauge",
        "bulkhead_pool_in_flight{pool=\"c\"} 4",
        "bulkhead_pool_in_flight{pool=\"a\"} 0",
        "bulkhead_pool_limit{pool=\"c\"} 4",
        "bulkhead_pool_waiting{pool=\"c\"} 1",
        "bulkhead_pool_max_waiting{pool=\"c\"} 2",
        "bulkhead_pool_utilization_percent{pool=\"c\"} 100",
        "bulkhead_pool_tenants_in_flight{pool=\"c\"} 5",
        "bulkhead_adaptive 0",
    ] {
        assert!(
            text.lines().any(|l| l == line),
            "missing {line:?} in\n{text}"
        );
    }
    req(addr, "POST", "/admin/release?dep=c");
    for c in callers {
        assert_eq!(c.join().unwrap(), 200);
    }
    let (_, _, text) = req(addr, "GET", "/metrics");
    assert!(text.contains("bulkhead_pool_in_flight{pool=\"c\"} 0\n"));
    assert_eq!(
        metric_sum(&text, "bulkhead_calls_total", "pool=\"c\",outcome=\"ok\""),
        5
    );
}

#[test]
fn rejections_are_counted_by_pool_and_reason() {
    let mut cfg = test_config();
    for d in &mut cfg.deps {
        d.max_waiting = 0;
    }
    let r = start(cfg);
    let addr = r.addr();
    req(addr, "POST", "/admin/hold?dep=c");
    let held: Vec<_> = (0..4)
        .map(|i| thread::spawn(move || get_json(addr, &format!("/call/c?tenant=t{i}")).0))
        .collect();
    wait_pool(addr, "c", |p| p["in_flight"] == 4);
    for _ in 0..3 {
        assert_eq!(req(addr, "GET", "/call/c?tenant=x").0, 503);
    }
    let (_, _, text) = req(addr, "GET", "/metrics");
    assert!(
        text.contains("bulkhead_rejections_total{pool=\"c\",reason=\"full\"} 3\n"),
        "{text}"
    );
    assert!(text.contains("bulkhead_calls_total{pool=\"c\",outcome=\"rejected\"} 3\n"));
    req(addr, "POST", "/admin/release?dep=c");
    for h in held {
        assert_eq!(h.join().unwrap(), 200);
    }
}

#[test]
fn request_ids_and_structured_logs() {
    let r = start(test_config());
    let addr = r.addr();
    let (s, h, _) = send(
        addr,
        "GET",
        "/call/a?tenant=acme",
        &[("X-Request-Id", "demo-42")],
        "",
    )
    .unwrap();
    assert_eq!(s, 200);
    assert_eq!(header(&h, "x-request-id"), Some("demo-42"));
    let (_, h, _) = req(addr, "GET", "/nope");
    let generated = header(&h, "x-request-id").unwrap().to_string();
    assert!(generated.starts_with("req-"), "{generated}");
    // An unsafe client id is replaced, not echoed.
    let (_, h, _) = send(addr, "GET", "/health", &[("X-Request-Id", "bad id\"")], "").unwrap();
    assert!(header(&h, "x-request-id").unwrap().starts_with("req-"));
    let logs = r.gateway.recent_logs();
    let line = logs
        .iter()
        .find(|l| l.contains("demo-42"))
        .expect("log line");
    let v: serde_json::Value = serde_json::from_str(line).unwrap();
    assert_eq!(
        (
            v["level"].as_str(),
            v["path"].as_str(),
            v["tenant"].as_str(),
            v["status"].as_u64()
        ),
        (Some("info"), Some("/call/a"), Some("acme"), Some(200))
    );
    let miss = logs.iter().find(|l| l.contains(&generated)).unwrap();
    assert!(miss.contains("\"level\":\"warn\"") && miss.contains("no such endpoint"));
}

#[test]
fn random_paths_do_not_create_new_series() {
    let r = start(test_config());
    for i in 0..20 {
        req(r.addr(), "GET", &format!("/scan/{i}"));
    }
    let (_, _, text) = req(r.addr(), "GET", "/metrics");
    assert!(text.contains("bulkhead_http_requests_total{endpoint=\"other\",status=\"404\"} 20\n"));
    assert!(!text.contains("scan"));
}

#[test]
fn a_short_real_load_run_is_correct() {
    let run = http_run(4, 100).unwrap();
    assert!(run.is_correct(), "{run:?}");
    assert_eq!(run.requests, 400);
}
