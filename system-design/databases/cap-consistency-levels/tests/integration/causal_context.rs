//! Vector clocks over HTTP (`--resolution vector-clock`): what the
//! `X-Causal-Context` header changes, and what happens without it.
//!
//! Author: Animesh Kumar Dubey

use crate::support::{admin, get, header, parse, put, quiet, req, start, Running};
use cap_consistency_levels::cluster::ClusterConfig;
use cap_consistency_levels::http::send;
use cap_consistency_levels::version::Resolution;
use serde_json::Value;
use std::net::SocketAddr;

fn clocks() -> Running {
    start(ClusterConfig {
        resolution: Resolution::VectorClock,
        ..quiet()
    })
}

/// A request with an optional context; returns (status, answer, new context).
fn call(
    a: SocketAddr,
    method: &str,
    target: &str,
    ctx: Option<&str>,
    body: &str,
) -> (u16, Value, Option<String>) {
    let hs: Vec<(&str, &str)> = ctx.map(|c| ("X-Causal-Context", c)).into_iter().collect();
    let (s, h, b) = send(a, method, target, &hs, body).unwrap();
    let new = header(&h, "x-causal-context").map(String::from);
    (s, parse(&b), new)
}

fn siblings(v: &Value) -> Vec<String> {
    let mut s: Vec<String> = v["siblings"]
        .as_array()
        .unwrap_or_else(|| panic!("no siblings in {v}"))
        .iter()
        .map(|x| x.as_str().unwrap().to_string())
        .collect();
    s.sort();
    s
}

#[test]
fn read_then_write_with_the_context_leaves_one_value() {
    let r = clocks();
    let a = r.addr();
    assert_eq!(put(a, "/kv/k?cl=all", "v0").0, 200);
    // Far more rounds than a context has entries, through every coordinator.
    for i in 1..=200 {
        let via = ["a0", "b0", "a1", "b1", "a2"][i % 5];
        let (s, v, ctx) = call(a, "GET", &format!("/kv/k?cl=quorum&via={via}"), None, "");
        assert_eq!((s, siblings(&v).len()), (200, 1), "round {i}: {v}");
        let ctx = ctx.expect("a context");
        assert!(ctx.len() < 4096, "round {i}: {} bytes", ctx.len());
        let target = format!("/kv/k?cl=quorum&via={via}");
        let (s, v, _) = call(a, "PUT", &target, Some(&ctx), &format!("v{i}"));
        assert_eq!(s, 200, "round {i}: {v}");
    }
    let (_, v) = get(a, "/kv/k?cl=all");
    assert_eq!(siblings(&v), ["v200"]);
}

#[test]
fn the_context_of_a_write_covers_the_next_write() {
    let r = clocks();
    let a = r.addr();
    let (_, _, ctx) = call(a, "PUT", "/kv/k?cl=all", None, "v1");
    let (s, _, _) = call(a, "PUT", "/kv/k?cl=all", ctx.as_deref(), "v2");
    assert_eq!(s, 200);
    assert_eq!(siblings(&get(a, "/kv/k?cl=all").1), ["v2"]);
}

#[test]
fn two_writers_with_the_same_context_become_siblings_and_a_merge_ends_them() {
    let r = clocks();
    let a = r.addr();
    call(a, "PUT", "/kv/cart?cl=all", None, "eggs,milk");
    let (_, _, ctx) = call(a, "GET", "/kv/cart?cl=all", None, "");
    call(a, "PUT", "/kv/cart?cl=all&via=a0", ctx.as_deref(), "eggs");
    call(a, "PUT", "/kv/cart?cl=all&via=a0", ctx.as_deref(), "milk");
    let (_, v, both) = call(a, "GET", "/kv/cart?cl=all", None, "");
    assert_eq!(
        siblings(&v),
        ["eggs", "milk"],
        "neither writer saw the other"
    );
    call(a, "PUT", "/kv/cart?cl=all", both.as_deref(), "empty");
    assert_eq!(siblings(&get(a, "/kv/cart?cl=all").1), ["empty"]);
    let (_, rep) = get(a, "/replicas/cart");
    assert_eq!(rep["converged"], true, "{rep}");
}

#[test]
fn writes_without_a_context_pile_up_only_to_the_limit() {
    let r = clocks();
    let a = r.addr();
    for i in 0..8 {
        assert_eq!(put(a, "/kv/k?cl=all", &format!("v{i}")).0, 200);
    }
    for i in 8..40 {
        let (s, v) = put(a, "/kv/k?cl=all", &format!("v{i}"));
        assert_eq!((s, v["outcome"].as_str()), (409, Some("conflict")), "{v}");
        assert!(v["error"].as_str().unwrap().contains("X-Causal-Context"));
    }
    let (_, v, ctx) = call(a, "GET", "/kv/k?cl=all", None, "");
    assert_eq!(siblings(&v).len(), 8, "{v}");
    // Other keys are not affected, and the merge opens this one again.
    assert_eq!(put(a, "/kv/other", "x").0, 200);
    let (s, _, _) = call(a, "PUT", "/kv/k?cl=all", ctx.as_deref(), "merged");
    assert_eq!(s, 200);
    assert_eq!(siblings(&get(a, "/kv/k?cl=all").1), ["merged"]);
    let (_, _, text) = req(a, "GET", "/metrics");
    let line = "kv_requests_total{op=\"put\",cl=\"all\",outcome=\"conflict\"} 32\n";
    assert!(text.contains(line), "{text}");
}

#[test]
fn both_sides_of_a_partition_stay_bounded_and_one_merge_clears_them() {
    let r = clocks();
    let a = r.addr();
    admin(a, "/admin/partition?groups=0,1,2,3,4");
    admin(a, "/admin/clock/advance?ms=2000");
    let mut accepted = 0;
    for via in ["a0", "a1", "a2", "b0", "b1"] {
        for i in 0..12 {
            let t = format!("/kv/k?cl=one&via={via}");
            accepted += u64::from(put(a, &t, &format!("{via}-{i}")).0 == 200);
        }
    }
    assert_eq!(accepted, 40, "8 for each of the 5 coordinators");
    admin(a, "/admin/heal");
    admin(a, "/admin/clock/advance?ms=5000");
    let (_, v, ctx) = call(a, "GET", "/kv/k?cl=all", None, "");
    assert_eq!(siblings(&v).len(), 40);
    let (s, _, _) = call(a, "PUT", "/kv/k?cl=all", ctx.as_deref(), "merged");
    assert_eq!(s, 200);
    assert_eq!(siblings(&get(a, "/kv/k?cl=all").1), ["merged"]);
}

#[test]
fn a_repeated_write_after_a_timeout_replaces_the_first_try() {
    let r = clocks();
    let a = r.addr();
    call(a, "PUT", "/kv/k?cl=all", None, "old");
    let (_, _, ctx) = call(a, "GET", "/kv/k?cl=all", None, "");
    admin(a, "/admin/crash?node=b1");
    // b1 is down and nobody has noticed: ALL times out, four replicas have it.
    let (s, _, again) = call(a, "PUT", "/kv/k?cl=all&via=a0", ctx.as_deref(), "new");
    assert_eq!(s, 504);
    let (s, _, _) = call(a, "PUT", "/kv/k?cl=quorum", again.as_deref(), "new");
    assert_eq!(s, 200);
    assert_eq!(siblings(&get(a, "/kv/k?cl=quorum").1), ["new"]);
}

#[test]
fn a_context_this_run_did_not_hand_out_is_refused() {
    let r = clocks();
    let a = r.addr();
    let (_, _, ctx) = call(a, "PUT", "/kv/k?cl=all", None, "v1");
    let ctx = ctx.unwrap();
    let (run, _) = ctx.split_once('/').unwrap();
    let many: Vec<String> = (1..=65).map(|i| format!("{i}:1")).collect();
    for bad in [
        "nonsense".to_string(),
        format!("{run}/x"),
        format!("{run}/1:-1"),
        "0/1:1".to_string(),                 // another run of the service
        format!("{run}/999:1"),              // a write that does not exist yet
        format!("{run}/{}", many.join(",")), // more than was ever handed out
    ] {
        let (s, v, _) = call(a, "PUT", "/kv/k?cl=all", Some(&bad), "v2");
        assert_eq!(s, 400, "{bad}: {v}");
    }
    assert_eq!(siblings(&get(a, "/kv/k?cl=all").1), ["v1"]);
}

#[test]
fn last_writer_wins_neither_sends_nor_reads_contexts() {
    let r = start(quiet());
    let (s, _, ctx) = call(r.addr(), "PUT", "/kv/k", Some("anything"), "v");
    assert_eq!((s, ctx), (200, None));
}
