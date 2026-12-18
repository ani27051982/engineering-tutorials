//! Observability over real HTTP: Prometheus metrics that count what the
//! requests did, bounded labels, request ids, JSON log lines, and a small
//! run of the HTTP load test.
//!
//! Author: Animesh Kumar Dubey

use crate::support::{admin, get, header, metric, put, quiet, req, start};
use cap_consistency_levels::cluster::ClusterConfig;
use cap_consistency_levels::http::send;
use cap_consistency_levels::loadtest::http_run;

#[test]
fn requests_are_counted_by_operation_level_and_outcome() {
    let r = start(quiet());
    let a = r.addr();
    put(a, "/kv/k?cl=quorum", "v1"); // put quorum ok
    admin(a, "/admin/clock/advance?ms=200"); // let it reach eu-west
    get(a, "/kv/k?cl=one&region=eu-west"); // get one ok
    get(a, "/kv/missing?cl=local_quorum"); // get local_quorum not_found
    admin(a, "/admin/partition");
    put(a, "/kv/k?cl=quorum&region=eu-west", "v2"); // put quorum timeout
    admin(a, "/admin/clock/advance?ms=1000");
    put(a, "/kv/k?cl=quorum&region=eu-west", "v3"); // put quorum unavailable
    get(a, "/kv/k?cl=all"); // get all unavailable
    let (s, h, text) = req(a, "GET", "/metrics");
    assert_eq!(s, 200);
    assert!(header(&h, "content-type")
        .unwrap()
        .starts_with("text/plain; version=0.0.4"));
    let m = |s: &str| metric(&text, s);
    assert_eq!(
        m("kv_requests_total{op=\"put\",cl=\"quorum\",outcome=\"ok\"}"),
        1
    );
    assert_eq!(
        m("kv_requests_total{op=\"get\",cl=\"one\",outcome=\"ok\"}"),
        1
    );
    assert_eq!(
        m("kv_requests_total{op=\"get\",cl=\"local_quorum\",outcome=\"not_found\"}"),
        1
    );
    assert_eq!(
        m("kv_requests_total{op=\"put\",cl=\"quorum\",outcome=\"timeout\"}"),
        1
    );
    assert_eq!(
        m("kv_requests_total{op=\"put\",cl=\"quorum\",outcome=\"unavailable\"}"),
        1
    );
    assert_eq!(
        m("kv_requests_total{op=\"get\",cl=\"all\",outcome=\"unavailable\"}"),
        1
    );
    // Latency per level: refusals are not latency samples, timeouts are.
    assert_eq!(m("kv_request_latency_seconds_count{cl=\"quorum\"}"), 2);
    assert_eq!(m("kv_request_latency_seconds_count{cl=\"all\"}"), 0);
    assert_eq!(
        m("kv_request_latency_seconds_bucket{cl=\"quorum\",le=\"+Inf\"}"),
        2
    );
    assert_eq!(m("kv_partitioned"), 1);
    assert_eq!(m("kv_node_up{node=\"b1\",region=\"eu-west\"}"), 1);
    assert_eq!(
        m("kv_http_requests_total{endpoint=\"kv\",status=\"200\"}"),
        2
    );
    assert_eq!(
        m("kv_http_requests_total{endpoint=\"kv\",status=\"404\"}"),
        1
    );
    assert_eq!(
        m("kv_http_requests_total{endpoint=\"kv\",status=\"503\"}"),
        2
    );
    assert_eq!(
        m("kv_http_requests_total{endpoint=\"kv\",status=\"504\"}"),
        1
    );
    assert!(
        m("kv_messages_lost_total") > 0,
        "the timed-out write lost its messages to us-east"
    );
}

#[test]
fn hints_and_handoff_show_in_metrics() {
    let r = start(quiet());
    let a = r.addr();
    admin(a, "/admin/crash?node=b1");
    for i in 0..10 {
        assert_eq!(put(a, &format!("/kv/k{i}?cl=quorum"), "v").0, 200);
    }
    let (_, _, text) = req(a, "GET", "/metrics");
    assert_eq!(metric(&text, "kv_hints_total{event=\"stored\"}"), 10);
    assert_eq!(metric(&text, "kv_hints_pending"), 10);
    assert_eq!(
        metric(&text, "kv_node_up{node=\"b1\",region=\"eu-west\"}"),
        0
    );
    assert_eq!(metric(&text, "kv_divergent_keys"), 10);
    admin(a, "/admin/restart?node=b1");
    admin(a, "/admin/clock/advance?ms=3000");
    let (_, _, text) = req(a, "GET", "/metrics");
    assert_eq!(metric(&text, "kv_hints_total{event=\"delivered\"}"), 10);
    assert_eq!(metric(&text, "kv_hints_pending"), 0);
    assert_eq!(
        metric(&text, "kv_replicas_repaired_total{cause=\"hint\"}"),
        10
    );
    assert_eq!(metric(&text, "kv_divergent_keys"), 0);
}

#[test]
fn read_repair_and_anti_entropy_show_in_metrics() {
    let r = start(ClusterConfig {
        hints: false,
        ..quiet()
    });
    let a = r.addr();
    admin(a, "/admin/crash?node=a2");
    for i in 0..10 {
        put(a, &format!("/kv/k{i}?cl=quorum"), "v");
    }
    admin(a, "/admin/restart?node=a2");
    admin(a, "/admin/clock/advance?ms=2000");
    // An ALL read sees a2 behind and repairs it before answering.
    let (s, v) = get(a, "/kv/k0?cl=all");
    assert_eq!(s, 200);
    assert_eq!(v["repaired"], 1, "{v}");
    admin(a, "/admin/anti-entropy");
    let (_, _, text) = req(a, "GET", "/metrics");
    assert!(metric(&text, "kv_read_repairs_total") >= 1);
    assert_eq!(
        metric(
            &text,
            "kv_replicas_repaired_total{cause=\"blocking_read_repair\"}"
        ),
        1
    );
    // The other 9 keys differ between a2 and each of its 4 peers; a2 takes
    // each of them once.
    assert_eq!(metric(&text, "kv_anti_entropy_keys_total"), 36);
    assert_eq!(
        metric(&text, "kv_replicas_repaired_total{cause=\"anti_entropy\"}"),
        9
    );
    assert!(metric(&text, "kv_anti_entropy_sessions_total") >= 1);
    assert_eq!(metric(&text, "kv_divergent_keys"), 0);
}

#[test]
fn labels_stay_bounded_whatever_the_paths_and_keys() {
    let r = start(quiet());
    let a = r.addr();
    for i in 0..30 {
        req(a, "GET", &format!("/random-{i}/x"));
        put(a, &format!("/kv/key-{i}?cl=one"), "v");
    }
    let (_, _, text) = req(a, "GET", "/metrics");
    assert_eq!(
        metric(
            &text,
            "kv_http_requests_total{endpoint=\"other\",status=\"404\"}"
        ),
        30
    );
    assert!(!text.contains("random-"));
    assert!(!text.contains("key-"), "keys are never labels");
    let series = text
        .lines()
        .filter(|l| l.starts_with("kv_requests_total{"))
        .count();
    assert_eq!(series, 1);
}

#[test]
fn request_ids_and_json_log_lines() {
    let r = start(quiet());
    let a = r.addr();
    let (_, h, _) = send(
        a,
        "PUT",
        "/kv/k?cl=local_quorum&region=eu-west",
        &[("X-Request-Id", "trace-42")],
        "v",
    )
    .unwrap();
    assert_eq!(header(&h, "x-request-id"), Some("trace-42"));
    let (_, h, _) = send(a, "GET", "/kv/nope?cl=one", &[], "").unwrap();
    let generated = header(&h, "x-request-id").unwrap().to_string();
    let logs = r.svc.recent_logs();
    assert_eq!(logs.len(), 2);
    let first: serde_json::Value = serde_json::from_str(&logs[0]).unwrap();
    assert_eq!(first["request_id"], "trace-42");
    assert_eq!(first["msg"], "request");
    assert_eq!(first["cl"], "local_quorum");
    assert!(
        first["coordinator"].as_str().unwrap().starts_with('b'),
        "an eu-west coordinator"
    );
    assert_eq!(first["outcome"], "ok");
    assert_eq!(first["status"], 200);
    assert!(
        first["simulated_latency_ms"]
            .as_str()
            .unwrap()
            .parse::<f64>()
            .unwrap()
            < 10.0
    );
    let second: serde_json::Value = serde_json::from_str(&logs[1]).unwrap();
    assert_eq!(second["request_id"], generated.as_str());
    assert_eq!(second["outcome"], "not_found");
    assert_eq!(second["level"], "info");
}

#[test]
fn a_small_http_load_test_is_correct() {
    let r = http_run(3, 80).unwrap();
    assert!(r.is_correct(), "{r:?}");
    assert_eq!(r.requests, 240);
    assert_eq!(r.metrics_requests, 240);
}
