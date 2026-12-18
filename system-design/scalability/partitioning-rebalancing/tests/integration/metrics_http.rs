//! `GET /metrics`, request ids and JSON logs over real HTTP, and a small
//! run of the HTTP load test.
//!
//! Author: Animesh Kumar Dubey

use crate::support::*;
use partitioning_rebalancing::loadtest::{http_run, metric_sum, metric_value, HttpRunConfig};

#[test]
fn metrics_show_per_node_gauges_and_rebalance_progress() {
    let r = start(test_config());
    let a = r.addr();
    req(a, "PUT", "/kv/a", "1");
    req(a, "GET", "/kv/a", "");
    req(a, "GET", "/kv/nope", "");
    let (s, h, text) = req(a, "GET", "/metrics", "");
    assert_eq!(s, 200);
    assert!(header(&h, "content-type")
        .unwrap()
        .starts_with("text/plain"));
    for line in [
        "# TYPE pr_node_partitions gauge",
        "pr_node_partitions{node=\"n1\"} 8",
        "pr_node_up{node=\"n4\"} 1",
        "pr_kv_ops_total{op=\"put\",result=\"ok\"} 1",
        "pr_kv_ops_total{op=\"get\",result=\"not_found\"} 1",
        "pr_migrations_active{phase=\"copying\"} 0",
        "pr_replica_skew_ratio 1.000",
        "pr_routing_version 1",
        "# TYPE pr_request_duration_seconds histogram",
    ] {
        assert!(
            text.lines().any(|l| l == line),
            "missing {line:?} in\n{text}"
        );
    }
    assert_eq!(req(a, "POST", "/admin/nodes?id=5", "").0, 202);
    wait_idle(a);
    let (_, _, text) = req(a, "GET", "/metrics", "");
    assert_eq!(metric_value(&text, "pr_moves_total"), 6);
    assert!(metric_value(&text, "pr_bytes_moved_total") > 0);
    assert_eq!(metric_sum(&text, "pr_node_partitions", "node=\"n5\""), 6);
    assert!(metric_value(&text, "pr_routing_version") > 6);
    assert_eq!(metric_value(&text, "pr_migrations_pending"), 0);
}

#[test]
fn every_request_gets_an_id_and_a_json_log_line() {
    let r = start(test_config());
    let a = r.addr();
    let (_, h, _) = req_h(
        a,
        "PUT",
        "/kv/user:7",
        &[("X-Request-Id", "trace-abc")],
        "x",
    );
    assert_eq!(header(&h, "x-request-id"), Some("trace-abc"));
    let (_, h, _) = req(a, "GET", "/kv/user:7", "");
    let generated = header(&h, "x-request-id").unwrap().to_string();
    assert!(generated.starts_with("req-"), "{generated}");
    // A hostile id is replaced, not echoed.
    let (_, h, _) = req_h(a, "GET", "/health", &[("X-Request-Id", "<script>")], "");
    assert_ne!(header(&h, "x-request-id"), Some("<script>"));
    let logs = r.service.recent_logs();
    let line = logs
        .iter()
        .find(|l| l.contains("trace-abc"))
        .expect("a log line for the request");
    let v: serde_json::Value = serde_json::from_str(line).expect("log lines are JSON");
    assert_eq!(v["msg"], "request");
    assert_eq!(v["request_id"], "trace-abc");
    assert_eq!(v["status"], 200);
    assert!(v["partition"].is_u64() && v["node"].is_string(), "{v}");
    // Rebalance steps are logged too.
    req(a, "POST", "/admin/nodes?id=5", "");
    wait_idle(a);
    let logs = r.service.recent_logs();
    for msg in ["migration started", "migration flipped"] {
        assert!(
            logs.iter()
                .any(|l| serde_json::from_str::<serde_json::Value>(l).unwrap()["msg"] == msg),
            "no {msg:?} log line"
        );
    }
}

#[test]
fn a_small_http_load_test_is_correct() {
    let run = http_run(&HttpRunConfig {
        clients: 4,
        ops_per_client: 200,
        keys_per_client: 20,
        preload_keys: 1_000,
        throttle_bytes_per_s: 1 << 20,
    })
    .expect("run");
    assert!(run.is_correct(), "{run:?}");
    assert_eq!(run.ops, 800);
    assert_eq!(run.keys_checked, 80);
}
