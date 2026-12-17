//! The demo mesh over real HTTP: identity, authz, routing, retries,
//! outlier ejection, tracing, config pushes, metrics and logs.
//!
//! Author: Animesh Kumar Dubey

use crate::support::{call, get, header, json, mesh, mesh_on, sample, wait_until};
use sidecar::app::Fault;
use sidecar::config::{encode, Applied};
use sidecar::identity::{spiffe, KeyRing, IDENTITY_HEADER, PEER_HEADER};
use sidecar::loadtest::http_run;
use sidecar::proxy::ManualClock;
use sidecar::trace::{TraceContext, TRACEPARENT};
use std::collections::BTreeSet;
use std::sync::atomic::Ordering;

#[test]
fn outbound_calls_round_robin_over_every_replica_with_the_callers_identity() {
    let m = mesh();
    let mut upstreams = BTreeSet::new();
    for i in 0..6 {
        let r = get(m.addr(), &format!("/outbound/inventory/items/{i}"));
        assert_eq!(r.0, 200, "{}", r.2);
        assert_eq!(header(&r, "x-mesh-attempts"), Some("1"));
        assert_eq!(header(&r, "x-mesh-flags"), Some("-"));
        let body = json(&r.2);
        assert_eq!(body["item"], i);
        // The inventory sidecar verified the orders sidecar's signature and
        // told its app who called.
        assert_eq!(body["peer"], spiffe("shop", "orders"));
        upstreams.insert(header(&r, "x-mesh-upstream").unwrap().to_string());
    }
    assert_eq!(upstreams.len(), 3, "every replica: {upstreams:?}");
    for rep in &m.inventory {
        assert_eq!(rep.state.requests.get(), 2, "{} got its share", rep.name);
    }
    assert_eq!(get(m.addr(), "/outbound/nowhere/1").0, 404);
}

#[test]
fn inbound_requires_a_valid_identity_and_an_allowed_caller() {
    let m = mesh();
    let r = get(m.addr(), "/orders/7");
    assert_eq!((r.0, header(&r, "x-mesh-flags")), (401, Some("UAEX")));
    assert_eq!(json(&r.2)["reason"], "missing");
    assert_eq!(m.orders_state.requests.get(), 0, "the app never saw it");

    let token = m.frontend_token(60_000);
    let r = call(m.addr(), "GET", "/orders/7", &[(IDENTITY_HEADER, &token)]);
    assert_eq!(r.0, 200, "{}", r.2);
    let body = json(&r.2);
    assert_eq!(
        (body["order"].as_u64(), body["inventory"]["item"].as_u64()),
        (Some(7), Some(7))
    );

    // A real identity of the mesh, but not one allowed to call orders.
    let keys = sidecar::mesh::demo_keys();
    let now = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .unwrap()
        .as_millis() as u64;
    let payments = keys.mint(&spiffe("shop", "payments"), now, 60_000);
    let r = call(
        m.addr(),
        "GET",
        "/orders/7",
        &[(IDENTITY_HEADER, &payments)],
    );
    assert_eq!((r.0, header(&r, "x-mesh-flags")), (403, Some("RBAC")));

    // Signed with a key the mesh does not trust.
    let foreign =
        KeyRing::new("k1", b"not the mesh key").mint(&spiffe("shop", "frontend"), now, 60_000);
    let r = call(m.addr(), "GET", "/orders/7", &[(IDENTITY_HEADER, &foreign)]);
    assert_eq!(
        (r.0, json(&r.2)["reason"].as_str()),
        (401, Some("bad_signature"))
    );

    let metrics = get(m.addr(), "/metrics").2;
    assert_eq!(
        sample(
            &metrics,
            "sidecar_identity_failures_total{reason=\"missing\"}"
        ),
        Some(1)
    );
    assert_eq!(
        sample(
            &metrics,
            "sidecar_identity_failures_total{reason=\"bad_signature\"}"
        ),
        Some(1)
    );
    assert_eq!(
        sample(&metrics, "sidecar_authz_denied_total{route=\"/orders/\"}"),
        Some(1)
    );
}

#[test]
fn an_expired_identity_is_refused_on_the_sidecars_clock() {
    let clock = ManualClock::new(1_000_000);
    let m = mesh_on(clock.clock());
    let token = m.frontend_token(60_000);
    assert_eq!(
        call(m.addr(), "GET", "/orders/1", &[(IDENTITY_HEADER, &token)]).0,
        200
    );
    clock.advance(61_000); // expired at +60 s, 2 s skew still allowed
    assert_eq!(
        call(m.addr(), "GET", "/orders/1", &[(IDENTITY_HEADER, &token)]).0,
        200
    );
    clock.advance(2_000);
    let r = call(m.addr(), "GET", "/orders/1", &[(IDENTITY_HEADER, &token)]);
    assert_eq!((r.0, json(&r.2)["reason"].as_str()), (401, Some("expired")));
    // The sidecars' own tokens are minted fresh per call, so the mesh
    // itself keeps working.
    assert_eq!(get(m.addr(), "/outbound/inventory/items/1").0, 200);
}

#[test]
fn a_spoofed_peer_header_never_reaches_the_app() {
    let m = mesh();
    let token = m.frontend_token(60_000);
    let admin = spiffe("ops", "admin");
    let r = call(
        m.addr(),
        "GET",
        "/orders/3",
        &[(IDENTITY_HEADER, &token), (PEER_HEADER, &admin)],
    );
    assert_eq!(r.0, 200);
    let seen = m.orders_state.last_peer.lock().unwrap().clone();
    assert_eq!(
        seen,
        Some(spiffe("shop", "frontend")),
        "the sidecar replaced the forged header"
    );
    // Straight at an inventory sidecar with only the forged header: refused.
    let inv = m.inventory[0].addr().unwrap();
    let r = call(
        inv,
        "GET",
        "/inventory/items/1",
        &[(PEER_HEADER, &spiffe("shop", "orders"))],
    );
    assert_eq!(r.0, 401);
}

#[test]
fn a_failing_replica_is_retried_elsewhere_then_ejected() {
    let m = mesh();
    m.inventory[1].state.set_fault(Fault::Fail);
    let mut attempts = Vec::new();
    for i in 0..12 {
        let r = get(m.addr(), &format!("/outbound/inventory/items/{i}"));
        assert_eq!(r.0, 200, "the retry hides the failure: {}", r.2);
        attempts.push(
            header(&r, "x-mesh-attempts")
                .unwrap()
                .parse::<u32>()
                .unwrap(),
        );
    }
    // Three consecutive failures eject replica 1 (for 10 s); after that no
    // request tries it at all.
    assert_eq!(
        attempts.iter().filter(|&&a| a == 2).count(),
        3,
        "{attempts:?}"
    );
    assert_eq!(m.inventory[1].state.requests.get(), 3);
    let clusters = json(&get(m.addr(), "/admin/clusters").2);
    let eps = clusters["clusters"][0]["endpoints"]
        .as_array()
        .unwrap()
        .clone();
    let ejected: Vec<bool> = eps
        .iter()
        .map(|e| e["ejected"].as_bool().unwrap())
        .collect();
    assert_eq!(ejected.iter().filter(|e| **e).count(), 1);
    let metrics = get(m.addr(), "/metrics").2;
    assert_eq!(
        sample(
            &metrics,
            "sidecar_outlier_ejections_total{cluster=\"inventory\"}"
        ),
        Some(1)
    );
    assert_eq!(
        sample(&metrics, "sidecar_retries_total{cluster=\"inventory\"}"),
        Some(3)
    );
    assert_eq!(
        sample(
            &metrics,
            "sidecar_upstream_tries_total{cluster=\"inventory\",outcome=\"5xx\"}"
        ),
        Some(3)
    );
}

#[test]
fn a_hanging_replica_times_out_per_try_and_the_request_still_succeeds() {
    let m = mesh();
    m.inventory[0].state.set_fault(Fault::Hang(1_500));
    let mut retried = 0;
    for i in 0..3 {
        let r = get(m.addr(), &format!("/outbound/inventory/items/{i}"));
        assert_eq!(r.0, 200);
        if header(&r, "x-mesh-attempts") == Some("2") {
            retried += 1;
        }
    }
    assert!(
        retried >= 1,
        "at least one request went to the hanging replica first"
    );
    // Each of those waited out one 250 ms per-try timeout, then succeeded.
    let metrics = get(m.addr(), "/metrics").2;
    assert_eq!(
        sample(
            &metrics,
            "sidecar_upstream_tries_total{cluster=\"inventory\",outcome=\"timeout\"}"
        ),
        Some(retried)
    );
    assert_eq!(
        sample(
            &metrics,
            "sidecar_requests_total{direction=\"outbound\",route=\"/inventory/\",status=\"200\"}"
        ),
        Some(3)
    );
}

#[test]
fn ejection_ends_on_the_sidecars_clock() {
    let clock = ManualClock::new(5_000_000);
    let m = mesh_on(clock.clock());
    m.inventory[2].state.set_fault(Fault::Fail);
    for i in 0..9 {
        assert_eq!(
            get(m.addr(), &format!("/outbound/inventory/items/{i}")).0,
            200
        );
    }
    let before = m.inventory[2].state.requests.get();
    m.inventory[2].state.set_fault(Fault::None);
    for i in 0..6 {
        get(m.addr(), &format!("/outbound/inventory/items/{i}"));
    }
    assert_eq!(m.inventory[2].state.requests.get(), before, "still ejected");
    clock.advance(10_000);
    for i in 0..6 {
        assert_eq!(
            get(m.addr(), &format!("/outbound/inventory/items/{i}")).0,
            200
        );
    }
    assert_eq!(
        m.inventory[2].state.requests.get(),
        before + 2,
        "back in the rotation"
    );
}

#[test]
fn the_trace_id_crosses_every_hop_unless_the_app_drops_it() {
    let m = mesh();
    let token = m.frontend_token(60_000);
    let incoming = TraceContext {
        trace_id: 0x0af7651916cd43dd8448eb211c80319c,
        span_id: 0xb7ad6b7169203331,
        sampled: true,
    };
    let r = call(
        m.addr(),
        "GET",
        "/orders/5",
        &[(IDENTITY_HEADER, &token), (TRACEPARENT, &incoming.header())],
    );
    assert_eq!(r.0, 200);
    let body = json(&r.2);
    let want = incoming.trace_hex();
    assert_eq!(body["trace_id"], want, "orders app");
    assert_eq!(
        body["inventory"]["trace_id"], want,
        "inventory app, two sidecars later"
    );
    // Every hop has a new span id.
    let seen = m
        .inventory
        .iter()
        .find_map(|r| r.state.last_traceparent.lock().unwrap().clone())
        .unwrap();
    let ctx = TraceContext::parse(&seen).unwrap();
    assert_eq!(ctx.trace_hex(), want);
    assert_ne!(ctx.span_id, incoming.span_id);
    // The access logs of both sidecars carry the same trace id.
    let logs = get(m.addr(), "/admin/logs?n=50").2;
    assert!(
        logs.matches(&want).count() >= 2,
        "inbound and outbound lines: {logs}"
    );

    // The one duty the app keeps: copying traceparent to its own calls.
    m.orders_state
        .propagate_trace
        .store(false, Ordering::Relaxed);
    let r = call(
        m.addr(),
        "GET",
        "/orders/6",
        &[(IDENTITY_HEADER, &token), (TRACEPARENT, &incoming.header())],
    );
    let body = json(&r.2);
    assert_eq!(body["trace_id"], want);
    assert_ne!(
        body["inventory"]["trace_id"], want,
        "the trace breaks in two"
    );
}

#[test]
fn config_pushes_are_acked_nacked_and_the_last_good_config_kept() {
    let m = mesh();
    assert_eq!(m.orders.version(), 1);
    // The control plane removes replica 0: an incremental push, ACKed.
    let replies = m.remove_endpoint(0);
    assert!(
        replies
            .iter()
            .any(|(p, r)| p == "orders-0" && matches!(r, Applied::Ack(2))),
        "{replies:?}"
    );
    assert_eq!(m.control.lock().unwrap().stats.delta, 1);
    let before = m.inventory[0].state.requests.get();
    for i in 0..6 {
        assert_eq!(
            get(m.addr(), &format!("/outbound/inventory/items/{i}")).0,
            200
        );
    }
    assert_eq!(
        m.inventory[0].state.requests.get(),
        before,
        "no traffic to a removed endpoint"
    );

    // A bad config (a route to a cluster that does not exist): NACK, 400,
    // and the sidecar keeps version 2 and keeps routing with it.
    let mut bad = m.snapshot();
    bad.version = 9;
    bad.routes.push(sidecar::config::Route {
        prefix: "/search/".into(),
        cluster: "search".into(),
    });
    let r = call(m.addr(), "POST", "/admin/config", &[]);
    assert_eq!(r.0, 400, "an empty body is NACKed too");
    let r = sidecar::http::send(m.addr(), "POST", "/admin/config", &[], &encode(&bad)).unwrap();
    assert_eq!(r.0, 400, "{}", r.2);
    assert!(r.2.contains("unknown cluster search"));
    assert_eq!(m.orders.version(), 2);
    assert_eq!(get(m.addr(), "/outbound/inventory/items/1").0, 200);
    // An old version replayed: 409, ignored.
    let mut old = m.snapshot();
    old.version = 1;
    let r = sidecar::http::send(m.addr(), "POST", "/admin/config", &[], &encode(&old)).unwrap();
    assert_eq!(r.0, 409);
    let cfg = json(&get(m.addr(), "/admin/config").2);
    assert_eq!(
        (cfg["version"].as_u64(), cfg["nacks"].as_u64()),
        (Some(2), Some(2))
    );
    let metrics = get(m.addr(), "/metrics").2;
    assert_eq!(sample(&metrics, "sidecar_config_version"), Some(2));
    assert_eq!(
        sample(
            &metrics,
            "sidecar_config_updates_total{type=\"full\",result=\"nack\"}"
        ),
        Some(2)
    );
    assert_eq!(
        sample(
            &metrics,
            "sidecar_config_updates_total{type=\"delta\",result=\"ack\"}"
        ),
        Some(1)
    );

    // Put it back through the demo admin endpoint.
    let r = call(m.addr(), "POST", "/admin/demo/add?replica=0", &[]);
    assert_eq!(r.0, 200, "{}", r.2);
    wait_until("orders runs version 3", || m.orders.version() == 3);
}

#[test]
fn metrics_and_access_logs_describe_each_request() {
    let m = mesh();
    let token = m.frontend_token(60_000);
    let r = call(
        m.addr(),
        "GET",
        "/orders/2",
        &[(IDENTITY_HEADER, &token), ("x-request-id", "test-req-1")],
    );
    assert_eq!(r.0, 200);
    assert_eq!(header(&r, "x-request-id"), Some("test-req-1"));
    let metrics = get(m.addr(), "/metrics").2;
    for line in [
        "sidecar_requests_total{direction=\"inbound\",route=\"/orders/\",status=\"200\"} 1",
        "sidecar_requests_total{direction=\"outbound\",route=\"/inventory/\",status=\"200\"} 1",
        "sidecar_ready 1",
        "sidecar_inbound_active 0",
    ] {
        assert!(
            metrics.lines().any(|l| l == line),
            "missing {line:?} in\n{metrics}"
        );
    }
    assert!(metrics.contains("sidecar_overhead_seconds_bucket"));
    let logs = json(&get(m.addr(), "/admin/logs?n=10").2);
    let lines = logs.as_array().unwrap();
    let inbound = lines
        .iter()
        .find(|l| l["direction"] == "inbound" && l["request_id"] == "test-req-1")
        .expect("inbound line");
    assert_eq!(inbound["peer"], spiffe("shop", "frontend"));
    assert_eq!(inbound["flags"], "-");
    let outbound = lines
        .iter()
        .find(|l| l["direction"] == "outbound")
        .expect("outbound line");
    assert_eq!(
        outbound["trace_id"], inbound["trace_id"],
        "one trace across the pod"
    );
    assert_eq!(outbound["tries"], 1);
}

#[test]
fn a_small_http_load_run_is_correct() {
    let r = http_run(2, 15).unwrap();
    assert!(r.is_correct(), "{r:?}");
    assert_eq!(r.paths.iter().map(|p| p.requests).sum::<u64>(), 90);
}
