//! Metrics, request ids, consistency levels and a short load test, all
//! through the real HTTP front end on 127.0.0.1 (port 0).
//!
//! Author: Animesh Kumar Dubey

use crate::support::{call, start};
use kvstore::cluster::Config;
use kvstore::http::send;
use kvstore::loadsim::{http_run, metric_value};

fn metrics(addr: std::net::SocketAddr) -> String {
    let (status, hdrs, text) = send(addr, "GET", "/metrics", &[], "").unwrap();
    assert_eq!(status, 200);
    assert!(hdrs
        .iter()
        .any(|(k, v)| k == "content-type" && v.starts_with("text/plain")));
    text
}

#[test]
fn metrics_count_operations_by_consistency_and_quorum_failures() {
    let s = start(Config::default());
    let a = s.addr();
    assert_eq!(
        call(a, "PUT", "/kv/user:1?consistency=all", None, "x").0,
        200
    );
    let prefs: Vec<String> = serde_json::from_value(
        call(a, "GET", "/ring/user:1", None, "").2["preference_list"].clone(),
    )
    .unwrap();
    assert_eq!(
        call(a, "POST", &format!("/admin/fail/{}", prefs[1]), None, "").0,
        200
    );
    let (status, _, body) = call(a, "GET", "/kv/user:1?consistency=all", None, "");
    assert_eq!(status, 503, "{body}");
    assert_eq!(
        call(a, "GET", "/kv/user:1?consistency=one", None, "").0,
        200
    );
    assert_eq!(
        call(a, "GET", "/kv/user:1?consistency=sometimes", None, "").0,
        400
    );
    let m = metrics(a);
    let v = |series: &str| {
        metric_value(&m, series).unwrap_or_else(|| panic!("{series} missing in\n{m}"))
    };
    assert_eq!(
        v("kv_operations_total{op=\"put\",consistency=\"all\",outcome=\"ok\"}"),
        1
    );
    assert_eq!(
        v("kv_operations_total{op=\"get\",consistency=\"all\",outcome=\"unavailable\"}"),
        1
    );
    assert_eq!(
        v("kv_operations_total{op=\"get\",consistency=\"one\",outcome=\"ok\"}"),
        1
    );
    assert_eq!(v("kv_quorum_failures_total{op=\"read\"}"), 1);
    assert_eq!(v(&format!("kv_node_up{{node=\"{}\"}}", prefs[1])), 0);
    assert_eq!(
        v("kv_requests_total{endpoint=\"kv_get\",status=\"503\"}"),
        1
    );
    assert!(v("kv_request_duration_seconds_count") >= 5);
}

#[test]
fn request_id_is_echoed_and_logged_as_json() {
    let s = start(Config::default());
    let (status, hdrs, _) = send(
        s.addr(),
        "PUT",
        "/kv/k",
        &[("X-Request-Id", "trace-42")],
        "v",
    )
    .unwrap();
    assert_eq!(status, 200);
    assert!(hdrs
        .iter()
        .any(|(k, v)| k == "x-request-id" && v == "trace-42"));
    let (_, hdrs, _) = send(s.addr(), "GET", "/kv/k", &[], "").unwrap();
    let generated = hdrs
        .iter()
        .find(|(k, _)| k == "x-request-id")
        .unwrap()
        .1
        .clone();
    assert!(generated.starts_with("req-"), "{generated}");
    let logs = s.service.recent_logs();
    let line = logs
        .iter()
        .find(|l| l.contains("\"request_id\":\"trace-42\""))
        .expect("logged");
    let parsed: serde_json::Value = serde_json::from_str(line).unwrap();
    assert_eq!(parsed["method"], "PUT");
    assert_eq!(parsed["status"], 200);
    assert!(logs
        .iter()
        .any(|l| l.contains(&format!("\"request_id\":\"{generated}\""))));
}

#[test]
fn crash_recover_and_membership_over_http() {
    let s = start(Config::default());
    let a = s.addr();
    for i in 0..50 {
        assert_eq!(call(a, "PUT", &format!("/kv/key-{i}"), None, "v").0, 200);
    }
    assert_eq!(call(a, "POST", "/admin/crash/c", None, "").0, 200);
    let (status, _, body) = call(a, "POST", "/admin/recover/c", None, "");
    assert_eq!(status, 200, "{body}");
    assert!(body["wal_replayed"].as_u64().unwrap() > 0, "{body}");
    assert_eq!(body["wal_damage"], serde_json::Value::Null);
    let (status, _, body) = call(a, "POST", "/admin/add-node/f", None, "");
    assert_eq!(status, 200, "{body}");
    assert!(body["keys_streamed"].as_u64().unwrap() > 0);
    assert_eq!(call(a, "POST", "/admin/remove-node/a", None, "").0, 200);
    for i in 0..50 {
        let (status, _, body) = call(a, "GET", &format!("/kv/key-{i}?consistency=all"), None, "");
        assert_eq!(
            (status, body["values"].clone()),
            (200, serde_json::json!(["v"])),
            "key-{i}"
        );
    }
    let m = metrics(a);
    assert_eq!(metric_value(&m, "kv_node_up{node=\"f\"}"), Some(1));
    assert_eq!(
        metric_value(&m, "kv_node_up{node=\"a\"}"),
        None,
        "a left the cluster"
    );
}

/// The short real-HTTP load test of `make load-test`, smaller: 4 clients,
/// 800 requests. Only correctness is checked, never speed.
#[test]
fn short_real_http_load_test_is_correct() {
    let r = http_run(4, 100).unwrap();
    assert_eq!(r.requests, 800);
    assert!(r.is_correct(), "{r:?}");
}
