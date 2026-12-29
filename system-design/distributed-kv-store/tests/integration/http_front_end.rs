//! The store through its HTTP front end on 127.0.0.1.
//!
//! Author: Animesh Kumar Dubey

use crate::support::{call, start, NODES};
use kvstore::cluster::{Config, MAX_SIBLINGS};
use std::collections::HashSet;
use std::thread;

#[test]
fn put_get_update_delete_over_http() {
    let s = start(Config::default());
    let (status, ctx, body) = call(s.addr(), "PUT", "/kv/user:1", None, "Ada");
    assert_eq!(status, 200, "{body}");
    assert_eq!(body["acks"], 3);
    let ctx = ctx.unwrap();
    assert_eq!(body["context"], ctx.as_str());

    let (status, read_ctx, body) = call(s.addr(), "GET", "/kv/user:1", None, "");
    assert_eq!(status, 200);
    assert_eq!(body["values"], serde_json::json!(["Ada"]));
    assert_eq!(read_ctx.as_deref(), Some(ctx.as_str()));

    let (status, ctx2, _) = call(s.addr(), "PUT", "/kv/user:1", Some(&ctx), "Ada Lovelace");
    assert_eq!(status, 200);
    assert_eq!(
        call(s.addr(), "GET", "/kv/user:1", None, "").2["values"],
        serde_json::json!(["Ada Lovelace"])
    );

    assert_eq!(
        call(s.addr(), "DELETE", "/kv/user:1", ctx2.as_deref(), "").0,
        200
    );
    let (status, _, body) = call(s.addr(), "GET", "/kv/user:1", None, "");
    assert_eq!(status, 404);
    assert_eq!(body["values"], serde_json::json!([null]));
}

/// Two clients write from the same context through different coordinators:
/// the next GET returns both values, and a PUT with the merged context
/// resolves them.
#[test]
fn concurrent_writes_over_http_return_siblings() {
    let s = start(Config::default());
    let addr = s.addr();
    let (_, ctx, _) = call(addr, "PUT", "/kv/cart", None, "milk");
    let ctx = ctx.unwrap();
    let prefs: Vec<String> = serde_json::from_value(
        call(addr, "GET", "/ring/cart", None, "").2["preference_list"].clone(),
    )
    .unwrap();
    let c1 = format!("/kv/cart?coordinator={}", prefs[0]);
    let c2 = format!("/kv/cart?coordinator={}", prefs[1]);
    let (t1, t2) = {
        let (ctx_a, ctx_b) = (ctx.clone(), ctx.clone());
        (
            thread::spawn(move || call(addr, "PUT", &c1, Some(&ctx_a), "milk,eggs").0),
            thread::spawn(move || call(addr, "PUT", &c2, Some(&ctx_b), "milk,bread").0),
        )
    };
    assert_eq!((t1.join().unwrap(), t2.join().unwrap()), (200, 200));
    let (status, merged_ctx, body) = call(addr, "GET", "/kv/cart", None, "");
    assert_eq!(status, 200);
    assert_eq!(
        body["values"],
        serde_json::json!(["milk,bread", "milk,eggs"])
    );
    call(
        addr,
        "PUT",
        "/kv/cart",
        merged_ctx.as_deref(),
        "milk,eggs,bread",
    );
    assert_eq!(
        call(addr, "GET", "/kv/cart", None, "").2["values"],
        serde_json::json!(["milk,eggs,bread"])
    );
}

/// The same through the default coordinator, which takes both writes; and
/// without any context, where every write adds a sibling until the limit.
#[test]
fn writes_that_have_not_seen_each_other_are_all_kept() {
    let s = start(Config::default());
    let addr = s.addr();
    let ctx = call(addr, "PUT", "/kv/cart", None, "milk").1;
    let one = call(addr, "PUT", "/kv/cart", ctx.as_deref(), "milk,eggs").2;
    let two = call(addr, "PUT", "/kv/cart", ctx.as_deref(), "milk,bread").2;
    assert_eq!(one["coordinator"], two["coordinator"]);
    let (_, merged, body) = call(addr, "GET", "/kv/cart", None, "");
    assert_eq!(
        body["values"],
        serde_json::json!(["milk,bread", "milk,eggs"])
    );
    let put = |ctx: Option<&str>, v: &str| call(addr, "PUT", "/kv/cart", ctx, v);
    assert_eq!(put(merged.as_deref(), "milk,eggs,bread").0, 200);
    for i in 1..MAX_SIBLINGS {
        assert_eq!(put(None, &format!("blind-{i}")).0, 200);
    }
    let (status, _, body) = put(None, "one too many");
    assert_eq!(status, 409, "{body}");
    assert_eq!(call(addr, "DELETE", "/kv/cart", None, "").0, 200);
    assert_eq!(call(addr, "GET", "/kv/cart", None, "").0, 404);
}

/// Failure injection over HTTP: a write while a replica is down is hinted,
/// the hint is delivered after recovery, and `/nodes` shows it all.
#[test]
fn hinted_handoff_through_the_admin_endpoints() {
    let s = start(Config::default());
    let addr = s.addr();
    let prefs: Vec<String> = serde_json::from_value(
        call(addr, "GET", "/ring/user:42", None, "").2["preference_list"].clone(),
    )
    .unwrap();
    assert_eq!(
        call(addr, "POST", &format!("/admin/fail/{}", prefs[1]), None, "").2["up"],
        false
    );
    let (status, _, body) = call(addr, "PUT", "/kv/user:42", None, "Ada");
    assert_eq!(status, 200);
    let hinted = body["hinted"].as_array().unwrap();
    assert_eq!(hinted.len(), 1);
    assert_eq!(hinted[0]["for"], prefs[1].as_str());
    let nodes = call(addr, "GET", "/nodes", None, "").2;
    let hints: u64 = nodes["nodes"]
        .as_array()
        .unwrap()
        .iter()
        .map(|n| n["hints"].as_u64().unwrap())
        .sum();
    assert_eq!(hints, 1);
    call(
        addr,
        "POST",
        &format!("/admin/recover/{}", prefs[1]),
        None,
        "",
    );
    let delivered = call(addr, "POST", "/admin/handoff", None, "").2;
    assert_eq!(delivered["delivered"][0]["to"], prefs[1].as_str());
    assert_eq!(
        s.service
            .cluster()
            .node(&prefs[1])
            .unwrap()
            .versions("user:42")
            .len(),
        1
    );
}

/// A replica wiped over HTTP is rebuilt by the anti-entropy endpoint.
#[test]
fn anti_entropy_endpoint_rebuilds_a_wiped_node() {
    let s = start(Config::default());
    let addr = s.addr();
    for i in 0..60 {
        assert_eq!(call(addr, "PUT", &format!("/kv/k{i}"), None, "v").0, 200);
    }
    let before = s.service.cluster().node("c").unwrap().len();
    call(addr, "POST", "/admin/wipe/c", None, "");
    assert_eq!(s.service.cluster().node("c").unwrap().len(), 0);
    let body = call(addr, "POST", "/admin/anti-entropy", None, "").2;
    let repaired: usize = body["exchanges"]
        .as_array()
        .unwrap()
        .iter()
        .map(|x| x["repaired_keys"].as_array().unwrap().len())
        .sum();
    assert_eq!(repaired, before);
    assert_eq!(s.service.cluster().node("c").unwrap().len(), before);
}

/// With two of a key's three replicas down and no stand-ins, reads and
/// writes answer 503 with the quorum numbers; lowering R and W over the
/// admin endpoint makes them available again.
#[test]
fn quorum_failures_are_503_until_r_and_w_are_lowered() {
    let s = start(Config {
        hinted_handoff: false,
        ..Config::default()
    });
    let addr = s.addr();
    call(addr, "PUT", "/kv/k", None, "v1");
    let prefs: Vec<String> =
        serde_json::from_value(call(addr, "GET", "/ring/k", None, "").2["preference_list"].clone())
            .unwrap();
    for p in &prefs[..2] {
        call(addr, "POST", &format!("/admin/fail/{p}"), None, "");
    }
    let (status, _, body) = call(addr, "GET", "/kv/k", None, "");
    assert_eq!(
        (status, body["needed"].as_u64(), body["got"].as_u64()),
        (503, Some(2), Some(1))
    );
    assert_eq!(call(addr, "PUT", "/kv/k", None, "v2").0, 503);
    assert_eq!(call(addr, "POST", "/admin/quorum?r=1&w=1", None, "").0, 200);
    assert_eq!(call(addr, "GET", "/kv/k", None, "").0, 200);
}

/// Eight clients write 25 keys each at the same time; every key reads
/// back with its own value and no write is lost.
#[test]
fn concurrent_clients_on_distinct_keys() {
    let s = start(Config::default());
    let addr = s.addr();
    let handles: Vec<_> = (0..8)
        .map(|t| {
            thread::spawn(move || {
                for i in 0..25 {
                    let (status, _, body) = call(
                        addr,
                        "PUT",
                        &format!("/kv/t{t}-k{i}"),
                        None,
                        &format!("{t}/{i}"),
                    );
                    assert_eq!(status, 200, "{body}");
                }
            })
        })
        .collect();
    for h in handles {
        h.join().unwrap();
    }
    let mut seen = HashSet::new();
    for t in 0..8 {
        for i in 0..25 {
            let body = call(addr, "GET", &format!("/kv/t{t}-k{i}"), None, "").2;
            assert_eq!(body["values"], serde_json::json!([format!("{t}/{i}")]));
            seen.insert((t, i));
        }
    }
    assert_eq!(seen.len(), 200);
    let nodes = call(addr, "GET", "/nodes", None, "").2;
    let stored: u64 = nodes["nodes"]
        .as_array()
        .unwrap()
        .iter()
        .map(|n| n["keys"].as_u64().unwrap())
        .sum();
    assert_eq!(stored, 200 * 3, "every key on exactly N = 3 nodes");
    assert_eq!(nodes["nodes"].as_array().unwrap().len(), NODES.len());
}

#[test]
fn bad_requests_over_http() {
    let s = start(Config::default());
    let addr = s.addr();
    for ctx in ["not a clock", "c:18446744073709551615", "zz:1"] {
        assert_eq!(call(addr, "PUT", "/kv/k", Some(ctx), "v").0, 400, "{ctx}");
    }
    assert_eq!(call(addr, "PATCH", "/kv/k", None, "v").0, 405);
    assert_eq!(call(addr, "GET", "/elsewhere", None, "").0, 404);
    assert_eq!(call(addr, "POST", "/admin/fail/nobody", None, "").0, 404);
}
