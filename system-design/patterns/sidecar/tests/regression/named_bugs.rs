//! One test per bug that is easy to reintroduce. Each name says the bug.
//!
//! Author: Animesh Kumar Dubey

use sidecar::config::{
    diff, encode, encode_delta, Applied, Cluster, ConfigClient, Snapshot, BASE_MISMATCH,
};
use sidecar::controlplane::{ControlPlane, Payload, PushMode};
use sidecar::http::{Handler, Request, Response, Server};
use sidecar::identity::{
    rotation_drill, spiffe, AuthzPolicy, KeyRing, IDENTITY_HEADER, PEER_HEADER,
};
use sidecar::lifecycle::{simulate_shutdown, simulate_startup, ExitPolicy, Lifecycle, StartOrder};
use sidecar::loadtest::metric_sum;
use sidecar::outbound::{retriable, ClusterState, Outbound, Outcome, RetryBudget};
use sidecar::proxy::{ManualClock, Sidecar, SidecarConfig};
use std::sync::Arc;

fn req(method: &str, path: &str, headers: &[(&str, &str)]) -> Request {
    Request {
        method: method.into(),
        raw_target: path.into(),
        path: path.into(),
        query: Vec::new(),
        headers: headers
            .iter()
            .map(|(k, v)| (k.to_string(), v.to_string()))
            .collect(),
        body: Vec::new(),
        peer: Some([127, 0, 0, 1].into()),
    }
}

fn keys() -> KeyRing {
    KeyRing::new("k1", b"regression key")
}

fn snap(version: u64, eps: &[&str]) -> Snapshot {
    let mut s = Snapshot::new(version).with("/inventory/", Cluster::new("inventory", eps));
    s.version = version;
    s
}

fn sidecar_with_app(app: Handler, clock: &ManualClock) -> (Arc<Sidecar>, Server) {
    let server = Server::start("127.0.0.1:0", app).unwrap();
    let mut cfg = SidecarConfig::new("inventory-0", &spiffe("shop", "inventory"), keys());
    cfg.app = Some(server.local_addr());
    cfg.authz = AuthzPolicy::allow("/inventory/", &[&spiffe("shop", "orders")]);
    cfg.clock = clock.clock();
    let sc = Arc::new(Sidecar::new(cfg));
    sc.apply_config(&encode(&snap(1, &["10.0.0.1:80"])));
    (sc, server)
}

#[test]
fn regression_app_starts_before_sidecar_ready() {
    // The app's first outbound call found a live sidecar with no routes.
    let concurrent = simulate_startup(StartOrder::Concurrent, 1_500);
    let held = simulate_startup(StartOrder::HoldAppUntilReady, 1_500);
    assert!(concurrent.app_restarts > 0 && concurrent.failed_calls > 0);
    assert_eq!((held.app_restarts, held.failed_calls), (0, 0));
    // A sidecar without config is live but not ready, and says why.
    let sc = Sidecar::new(SidecarConfig::new("p", &spiffe("shop", "orders"), keys()));
    assert_eq!(sc.handle(&req("GET", "/health", &[])).status, 200);
    assert_eq!(sc.handle(&req("GET", "/ready", &[])).status, 503);
    let r = sc.handle(&req("GET", "/outbound/inventory/items/1", &[]));
    assert_eq!(r.status, 503);
    assert!(r
        .headers
        .iter()
        .any(|(k, v)| k == "x-mesh-flags" && v == "NC"));
}

#[test]
fn regression_sidecar_exits_before_app_drains() {
    assert!(simulate_shutdown(ExitPolicy::Immediately).failed > 0);
    assert_eq!(
        simulate_shutdown(ExitPolicy::WhenAppDone { max_ms: 30_000 }).failed,
        0
    );
    let mut lc = Lifecycle::new(2_000, ExitPolicy::WhenAppDone { max_ms: 30_000 });
    lc.on_config_applied();
    lc.begin_drain(0);
    assert!(
        lc.accepts_outbound(),
        "outbound keeps working while the app finishes"
    );
    assert!(!lc.may_exit(10_000, 1), "the app still has a request");
    assert!(lc.may_exit(10_000, 0));
    assert!(lc.may_exit(30_000, 1), "bounded by max_ms");
}

#[test]
fn regression_bad_config_replaces_last_good() {
    let sc = Sidecar::new(SidecarConfig::new("p", &spiffe("shop", "orders"), keys()));
    assert_eq!(
        sc.apply_config(&encode(&snap(1, &["10.0.0.1:80"]))),
        Applied::Ack(1)
    );
    for bad in [
        "version 2\ncluster inventory timeout_ms=0\nroute /inventory/ inventory\n".to_string(),
        encode(&snap(2, &["10.0.0.1:80", "10.0.0.1:80"])),
        encode(&snap(2, &["no-port"])),
        "garbage".to_string(),
    ] {
        assert!(
            matches!(sc.apply_config(&bad), Applied::Nack { kept: 1, .. }),
            "{bad}"
        );
        assert_eq!(sc.version(), 1);
        assert_eq!(
            sc.handle(&req("GET", "/ready", &[])).status,
            200,
            "still ready on the last good config"
        );
    }
}

#[test]
fn regression_delta_applied_on_wrong_base_version() {
    let v1 = snap(1, &["10.0.0.1:80"]);
    let v2 = snap(2, &["10.0.0.2:80"]);
    let v3 = snap(3, &["10.0.0.3:80"]);
    let mut c = ConfigClient::new();
    c.apply_full(Arc::new(v1.clone()));
    // A delta from 2 to 3 must not be applied on top of 1.
    match c.apply_text(&encode_delta(&diff(&v2, &v3))) {
        Applied::Nack {
            kept: 1,
            rejected: 3,
            error,
        } => assert!(error.contains(BASE_MISMATCH)),
        other => panic!("{other:?}"),
    }
    assert_eq!(
        c.current().unwrap().clusters["inventory"].endpoints,
        vec!["10.0.0.1:80"]
    );
    // The control plane answers a base mismatch with a full snapshot.
    let mut cp = ControlPlane::new(PushMode::Incremental);
    cp.subscribe("p", None);
    cp.publish(v1);
    let first = cp.push_for("p").unwrap();
    cp.on_reply("p", &Applied::Ack(first.version));
    cp.publish(v2);
    let delta = cp.push_for("p").unwrap();
    assert!(!delta.is_full());
    cp.on_reply(
        "p",
        &Applied::Nack {
            kept: 0,
            rejected: delta.version,
            error: format!("{BASE_MISMATCH}: have 0"),
        },
    );
    let again = cp.push_for("p").unwrap();
    assert!(matches!(again.payload, Payload::Full(_)));
}

#[test]
fn regression_stale_push_rolls_back_config() {
    let mut c = ConfigClient::new();
    c.apply_full(Arc::new(snap(5, &["10.0.0.5:80"])));
    assert_eq!(
        c.apply_full(Arc::new(snap(4, &["10.0.0.4:80"]))),
        Applied::Stale {
            kept: 5,
            offered: 4
        }
    );
    assert_eq!(
        c.apply_full(Arc::new(snap(5, &["10.0.0.4:80"]))),
        Applied::Stale {
            kept: 5,
            offered: 5
        }
    );
    assert_eq!(c.version(), 5);
    assert_eq!(
        c.current().unwrap().clusters["inventory"].endpoints,
        vec!["10.0.0.5:80"]
    );
}

#[test]
fn regression_retry_storm_without_budget() {
    // 1,000 requests in one second, every one failing: a 20% budget (plus
    // 10/s) allows at most 200 + 100 retries over the 10 s window.
    let mut b = RetryBudget::new(20, 10);
    let mut allowed = 0;
    for i in 0..1_000 {
        b.on_request(i);
        if b.try_retry(i) {
            allowed += 1;
        }
    }
    assert!(allowed <= 300, "{allowed}");
    assert_eq!(b.refused, 1_000 - allowed);
}

#[test]
fn regression_outlier_ejects_every_endpoint() {
    let mut c = Cluster::new("inventory", &["a:1", "b:1", "c:1", "d:1"]);
    c.outlier.consecutive_errors = 1;
    c.outlier.max_ejection_pct = 50;
    let mut ob = Outbound::new(1);
    ob.set_snapshot(Arc::new(Snapshot::new(1).with("/inventory/", c)));
    for ep in ["a:1", "b:1", "c:1", "d:1"] {
        ob.record("inventory", ep, Outcome::Status5xx, 0);
    }
    let st: &ClusterState = ob.cluster("inventory").unwrap();
    assert_eq!(st.ejected(0), 2, "never more than 50% of the cluster");
    assert!(
        ob.pick("inventory", 0, &[]).is_ok(),
        "something is always pickable"
    );
    // One endpoint, ejected: panic mode still sends to it.
    let mut one = Cluster::new("solo", &["s:1"]);
    one.outlier.consecutive_errors = 1;
    let mut ob = Outbound::new(1);
    ob.set_snapshot(Arc::new(Snapshot::new(1).with("/solo/", one)));
    assert!(ob.record("solo", "s:1", Outcome::Timeout, 0));
    assert_eq!(ob.pick("solo", 1, &[]).map(|p| p.1), Ok("s:1".to_string()));
}

#[test]
fn regression_spoofed_peer_header_reaches_app() {
    let echo: Handler =
        Arc::new(|r: &Request| Response::json(200, format!("{:?}", r.header(PEER_HEADER))));
    let clock = ManualClock::new(1_000);
    let (sc, _app) = sidecar_with_app(echo, &clock);
    let token = keys().mint(&spiffe("shop", "orders"), 1_000, 60_000);
    let forged = spiffe("ops", "admin");
    let r = sc.handle(&req(
        "GET",
        "/inventory/items/1",
        &[
            (IDENTITY_HEADER, &token),
            (PEER_HEADER, &forged),
            ("X-Mesh-Peer", &forged),
        ],
    ));
    assert_eq!(r.status, 200);
    assert_eq!(
        r.body_text(),
        format!("Some({:?})", spiffe("shop", "orders"))
    );
}

#[test]
fn regression_retry_on_non_idempotent_post() {
    assert!(
        !retriable("POST", Outcome::Timeout),
        "the server may have done it"
    );
    assert!(!retriable("POST", Outcome::Status5xx));
    assert!(!retriable("PATCH", Outcome::Timeout));
    assert!(
        retriable("POST", Outcome::ConnectFailure),
        "nothing reached the server"
    );
    assert!(retriable("GET", Outcome::Timeout));
    assert!(retriable("PUT", Outcome::Status5xx));
}

#[test]
fn regression_key_rotated_in_one_step() {
    assert!(rotation_drill(false).refused > 0);
    assert_eq!(rotation_drill(true).refused, 0);
    // Staged: a token signed with the old key stays valid until retired.
    let mut k = keys();
    let old = k.mint(&spiffe("shop", "orders"), 0, 60_000);
    k.trust("k2", b"next key");
    k.sign_with("k2");
    assert!(k.verify(&old, 1_000).is_ok());
    k.retire("k1", 62_000);
    assert!(k.verify(&old, 59_000).is_ok());
    assert_eq!(
        k.verify(&old, 62_000).err().map(|e| e.as_str()),
        Some("key_retired")
    );
    assert!(k
        .verify(&k.mint(&spiffe("shop", "orders"), 0, 60_000), 1_000)
        .is_ok());
}

#[test]
fn regression_unbounded_metric_labels_from_random_paths() {
    let clock = ManualClock::new(1_000);
    let echo: Handler = Arc::new(|_: &Request| Response::json(200, "{}".into()));
    let (sc, _app) = sidecar_with_app(echo, &clock);
    let token = keys().mint(&spiffe("shop", "orders"), 1_000, 60_000);
    for i in 0..200 {
        sc.handle(&req("GET", &format!("/outbound/random-{i}/x"), &[]));
        sc.handle(&req(
            "GET",
            &format!("/scan/{i}"),
            &[(IDENTITY_HEADER, &token)],
        ));
        sc.handle(&req(
            "GET",
            &format!("/inventory/items/{i}"),
            &[(IDENTITY_HEADER, &token)],
        ));
    }
    let m = sc.render_metrics();
    let series = m
        .lines()
        .filter(|l| l.starts_with("sidecar_requests_total{"))
        .count();
    assert!(
        series <= 3,
        "route labels come from config and policy, not paths:\n{m}"
    );
    assert_eq!(
        metric_sum(&m, "sidecar_requests_total", &["direction=\"inbound\""]),
        400
    );
}

#[test]
fn regression_tampered_expiry_extends_token() {
    let k = keys();
    let token = k.mint(&spiffe("shop", "orders"), 0, 60_000);
    let extended = token.replace("exp=60000", "exp=99999999");
    assert_eq!(
        k.verify(&extended, 1_000).err().map(|e| e.as_str()),
        Some("bad_signature")
    );
    // Checked before the times, so an expired tampered token is also a
    // signature failure (the metric shows an attack, not a clock problem).
    assert_eq!(
        k.verify(&extended, 100_000_000).err().map(|e| e.as_str()),
        Some("bad_signature")
    );
}

#[test]
fn regression_health_reset_on_every_config_push() {
    let mut c = Cluster::new("inventory", &["a:1", "b:1", "c:1"]);
    c.outlier.consecutive_errors = 1;
    let mut ob = Outbound::new(1);
    ob.set_snapshot(Arc::new(Snapshot::new(1).with("/inventory/", c.clone())));
    assert!(ob.record("inventory", "b:1", Outcome::Timeout, 0));
    // An unrelated push (one more endpoint) must not forgive b.
    c.endpoints.push("d:1".into());
    ob.set_snapshot(Arc::new(Snapshot::new(2).with("/inventory/", c)));
    let st = ob.cluster("inventory").unwrap();
    assert!(st.is_ejected(1, 10), "b is still ejected");
    assert!(!st.is_ejected(3, 10));
}

#[test]
fn regression_unsafe_request_id_echoed_back() {
    let clock = ManualClock::new(1_000);
    let echo: Handler = Arc::new(|_: &Request| Response::json(200, "{}".into()));
    let (sc, _app) = sidecar_with_app(echo, &clock);
    let token = keys().mint(&spiffe("shop", "orders"), 1_000, 60_000);
    let long = "x".repeat(500);
    for bad in [long.as_str(), "id with spaces", "<script>"] {
        let r = sc.handle(&req(
            "GET",
            "/inventory/items/1",
            &[(IDENTITY_HEADER, &token), ("x-request-id", bad)],
        ));
        let rid = r
            .headers
            .iter()
            .find(|(k, _)| k.eq_ignore_ascii_case("x-request-id"))
            .map(|(_, v)| v.clone())
            .unwrap();
        assert!(rid.starts_with("inventory-0-"), "{bad:?} replaced by {rid}");
    }
}
