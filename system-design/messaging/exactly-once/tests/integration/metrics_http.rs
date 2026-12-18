//! `GET /metrics`, request ids and log lines over real HTTP, and a short
//! real load run.
//!
//! Author: Animesh Kumar Dubey

use crate::support::{body, header, pay, req, start};
use exactly_once::http::send;
use exactly_once::loadtest::{http_run, metric_sum};

#[test]
fn metrics_count_payments_and_caught_duplicates() {
    let r = start();
    let a = r.addr();
    pay(a, None, &body("p-1", "acct-1", 100));
    pay(a, None, &body("p-1", "acct-1", 100));
    pay(a, Some("other"), &body("p-1", "acct-1", 100));
    req(
        a,
        "POST",
        "/admin/faults?lose_ack=1&card_timeout=1&crash_before_commit=1",
    );
    pay(a, None, &body("p-2", "acct-2", 50));
    let (s, h, text) = req(a, "GET", "/metrics");
    assert_eq!(s, 200);
    assert!(header(&h, "content-type")
        .unwrap()
        .starts_with("text/plain; version=0.0.4"));
    for line in [
        "# TYPE eos_ledger_applied_total counter",
        "eos_ledger_applied_total 2",
        "eos_ledger_total_cents 150",
        "eos_card_charged_cents 150",
        "eos_ledger_minus_card_cents 0",
        "eos_producer_retries_total 1",
        "eos_sink_crashes_total 1",
        "eos_open_transactions 0",
        "eos_payments_total{outcome=\"applied\"} 2",
        "eos_payments_total{outcome=\"replayed\"} 1",
        "eos_payments_total{outcome=\"already_applied\"} 1",
        "eos_duplicates_caught_total{layer=\"api_key\"} 1",
        "eos_duplicates_caught_total{layer=\"broker_sequence\"} 1",
        "eos_duplicates_caught_total{layer=\"inbox\"} 2",
        "eos_duplicates_caught_total{layer=\"card_key\"} 1",
        "eos_admin_actions_total{action=\"faults\"} 1",
    ] {
        assert!(
            text.lines().any(|l| l == line),
            "missing {line:?} in\n{text}"
        );
    }
    assert_eq!(metric_sum(&text, "eos_consumer_lag_records", ""), 0);
    assert_eq!(metric_sum(&text, "eos_inbox_rows", "partition"), 2);
    assert!(metric_sum(&text, "eos_request_duration_seconds_count", "") >= 5);
}

#[test]
fn request_ids_are_echoed_and_logged() {
    let r = start();
    let a = r.addr();
    let (_, h, _) = send(
        a,
        "POST",
        "/payments",
        &[("X-Request-Id", "trace-42")],
        &body("p-5", "acct-5", 10),
    )
    .unwrap();
    assert_eq!(header(&h, "x-request-id"), Some("trace-42"));
    let (_, h, _) = send(
        a,
        "GET",
        "/health",
        &[("X-Request-Id", "bad id with spaces")],
        "",
    )
    .unwrap();
    assert!(header(&h, "x-request-id").unwrap().starts_with("req-"));
    let logs = r.service.recent_logs();
    let line = logs
        .iter()
        .find(|l| l.contains("trace-42"))
        .expect("logged");
    let v: serde_json::Value = serde_json::from_str(line).unwrap();
    assert_eq!(v["request_id"], "trace-42");
    assert_eq!(v["payment_id"], "p-5");
    assert_eq!(v["outcome"], "applied");
    assert_eq!(v["status"], 201);
    for l in &logs {
        serde_json::from_str::<serde_json::Value>(l).expect("every log line is JSON");
    }
}

#[test]
fn metric_labels_stay_bounded() {
    let r = start();
    let a = r.addr();
    for i in 0..50 {
        req(a, "GET", &format!("/junk/{i}"));
        pay(a, None, &body(&format!("q-{i}"), &format!("acct-{i}"), 1));
    }
    let (_, _, text) = req(a, "GET", "/metrics");
    let series = text
        .lines()
        .filter(|l| l.starts_with("eos_http_requests_total{"))
        .count();
    assert!(series <= 4, "endpoint labels are a fixed set:\n{text}");
    assert!(
        !text.contains("acct-"),
        "no account or payment ids in labels"
    );
}

#[test]
fn a_small_http_load_run_is_correct() {
    let run = http_run(4, 100, 5).unwrap();
    assert!(run.is_correct(), "{run:?}");
    assert_eq!(run.requests, 400 + 40 + 16);
    assert_eq!(run.caught, [40, 5, 5 + 16, 5]);
}
