//! Failure injection on the virtual clock (1,000 sidecars), the
//! consistency anomaly of a config applied piece by piece, and key
//! rotation. Each test is one row of the README's failure table.
//!
//! Author: Animesh Kumar Dubey

use sidecar::config::{Applied, Cluster, ConfigClient, Route, Snapshot};
use sidecar::controlplane::{ControlPlane, PushMode};
use sidecar::identity::rotation_drill;
use sidecar::outbound::{Flag, Outbound};
use sidecar::sim::{run_rollout, run_storm, run_traffic, TrafficReport};
use std::sync::{Arc, OnceLock};

fn traffic() -> &'static [TrafficReport] {
    static T: OnceLock<Vec<TrafficReport>> = OnceLock::new();
    T.get_or_init(|| run_traffic().1)
}

fn row(name: &str) -> &'static TrafficReport {
    traffic()
        .iter()
        .find(|r| r.name == name)
        .unwrap_or_else(|| panic!("no row {name}"))
}

#[test]
fn a_black_hole_endpoint_costs_a_tenth_of_requests_until_retries_or_ejection() {
    let bare = row("no retries, no outlier detection");
    assert!(
        bare.success_pct < 92.0,
        "one endpoint of ten: {}",
        bare.success_pct
    );
    assert!(
        bare.p99_ms >= 190.0,
        "each bad try waits out the 200 ms per-try timeout"
    );
    let retries = row("retries (2, budget 20%)");
    assert_eq!(retries.success_pct, 100.0);
    assert!(
        retries.p95_ms > 200.0,
        "retries hide the error but not the wait"
    );
    let both = row("retries + outlier detection");
    assert_eq!(both.success_pct, 100.0);
    assert!(
        both.p95_ms < 10.0,
        "once ejected, the slow path is gone: {}",
        both.p95_ms
    );
    assert!(both.tries_per_request < retries.tries_per_request);
    assert_eq!(
        both.sidecars_ejected, 1_000,
        "every sidecar detects it on its own"
    );
    assert!(both.bad_tries_pct < retries.bad_tries_pct / 4.0);
}

#[test]
fn per_sidecar_outlier_detection_is_slow_at_low_traffic_per_sidecar() {
    // 10 req/s per sidecar, a tenth of it to the bad endpoint: 5 consecutive
    // failures take about 5 s to collect, on each of the 1,000 sidecars.
    let r = row("outlier detection");
    assert!(
        r.detect_p50_ms > 3_000.0 && r.detect_p50_ms < 7_000.0,
        "{}",
        r.detect_p50_ms
    );
    assert!(
        r.success_pct < 99.0,
        "until then each sidecar still sends it traffic"
    );
}

#[test]
fn with_the_control_plane_down_the_data_plane_keeps_its_last_config() {
    let up = row("+ endpoint removed, control plane up");
    let down = row("+ endpoint removed, control plane down");
    // The removed endpoint stays in every sidecar's config: its tries fail
    // to connect and are retried, so nothing is lost; it only costs tries.
    assert_eq!(down.success_pct, 100.0);
    assert!(down.tries_per_request > up.tries_per_request);

    // A sidecar whose control plane is gone serves with what it has.
    let mut c = ConfigClient::new();
    let snap = Snapshot::new(4).with(
        "/inventory/",
        Cluster::new("inventory", &["10.0.0.1:80", "10.0.0.2:80"]),
    );
    assert_eq!(c.apply_full(Arc::new(snap)), Applied::Ack(4));
    let mut ob = Outbound::new(1);
    ob.set_snapshot(c.current().unwrap().clone());
    for _ in 0..4 {
        assert!(ob.route("/inventory/items/1").is_ok());
        assert!(ob.pick("inventory", 0, &[]).is_ok());
    }
}

#[test]
fn retries_without_a_budget_turn_a_partial_outage_into_a_total_one() {
    let (_, storm) = run_storm();
    let by = |n: &str| storm.iter().find(|r| r.name == n).unwrap();
    // Average success of the 15 seconds after the fault, in whole percent:
    // the README and the image quote these.
    let after = |n: &str| {
        let s = &by(n).success_by_second;
        assert!(s[..5].iter().all(|&v| v > 99.0), "{n}: healthy until 5 s");
        (s[5..].iter().sum::<f64>() / 15.0).round()
    };
    assert_eq!(after("no retries"), 70.0);
    assert_eq!(after("3 retries, no budget"), 3.0);
    assert_eq!(after("3 retries, budget 20%"), 63.0);
    let all = by("3 retries, no budget");
    assert!(all.success_by_second[6..19].iter().all(|&v| v == 0.0));
    // The run has 5 healthy seconds of 20 with one try per request.
    let tries_after = (all.tries_per_request * 20.0 - 5.0) / 15.0;
    assert!(tries_after > 3.85, "load on the upstream x{tries_after}");
    let budget = by("3 retries, budget 20%");
    assert!(budget.tries_per_request < 1.35);
    assert!(budget.budget_refused > 0);
    // Ejecting 3 of 10 moves their share onto the other 7: 1,429 tries/s
    // each against a capacity of 1,500, and bursts tip survivors over.
    assert_eq!(after("3 retries, budget 20%, outlier detection"), 37.0);
}

#[test]
fn a_full_push_to_a_thousand_sidecars_is_ten_times_slower_than_a_delta() {
    let (_, _, rollout) = run_rollout();
    let by = |n: &str| rollout.iter().find(|r| r.name == n).unwrap();
    let full = by("full push, whole mesh");
    let inc = by("incremental, whole mesh");
    assert!(
        full.converge_p99_ms > 5.0 * inc.converge_p99_ms,
        "{} vs {}",
        full.converge_p99_ms,
        inc.converge_p99_ms
    );
    assert!(full.deploy_mb > 50.0 * inc.deploy_mb);
    // Scoping cuts what every sidecar holds and what a restart costs.
    let scoped = by("incremental, scoped");
    assert!(scoped.config_kb * 10.0 < inc.config_kb);
    assert!(scoped.cold_p99_ms < inc.cold_p99_ms);
    assert!(
        scoped.affected < inc.affected,
        "only the callers of svc-000 get the change"
    );
}

#[test]
fn a_config_applied_piece_by_piece_routes_to_a_cluster_that_is_not_there_yet() {
    // Version 2 adds a route /search/ and the cluster it points to. The
    // consistency model here: each sidecar swaps in a whole validated
    // snapshot at once, so it runs exactly one version (versions differ
    // between sidecars for a while, but never within one).
    let v1 = Snapshot::new(1).with("/inventory/", Cluster::new("inventory", &["10.0.0.1:80"]));
    let v2 = v1
        .clone()
        .with("/search/", Cluster::new("search", &["10.0.9.1:80"]));
    let mut ob = Outbound::new(1);

    // The alternative: apply resources as they arrive (routes first).
    let mut half = v1.clone();
    half.version = 2;
    half.routes.push(Route {
        prefix: "/search/".into(),
        cluster: "search".into(),
    });
    ob.set_snapshot(Arc::new(half.clone()));
    assert_eq!(
        ob.route("/search/q").err(),
        Some(Flag::NoRoute),
        "the anomaly: a route to nothing"
    );
    // A validating client never runs that state: it is NACKed.
    let mut c = ConfigClient::new();
    c.apply_full(Arc::new(v1.clone()));
    assert!(matches!(
        c.apply_full(Arc::new(half)),
        Applied::Nack { kept: 1, .. }
    ));

    let mut whole = v2.clone();
    whole.version = 2;
    assert_eq!(c.apply_full(Arc::new(whole)), Applied::Ack(2));
    ob.set_snapshot(c.current().unwrap().clone());
    assert!(ob.route("/search/q").is_ok());
}

#[test]
fn during_a_push_sidecars_disagree_until_each_has_acked() {
    let mut cp = ControlPlane::new(PushMode::Incremental);
    let pods = ["a", "b", "c"];
    for p in pods {
        cp.subscribe(p, None);
    }
    let mut clients: Vec<ConfigClient> = pods.iter().map(|_| ConfigClient::new()).collect();
    let snap = |eps: &[&str]| Snapshot::new(0).with("/inventory/", Cluster::new("inventory", eps));
    cp.publish(snap(&["10.0.0.1:80", "10.0.0.2:80"]));
    for (p, c) in pods.iter().zip(clients.iter_mut()) {
        let push = cp.push_for(p).unwrap();
        let r = c.apply_text(&push.text());
        cp.on_reply(p, &r);
    }
    cp.publish(snap(&["10.0.0.1:80", "10.0.0.3:80"]));
    // Only `a` has been pushed so far: eventual consistency across sidecars.
    let push = cp.push_for("a").unwrap();
    let r = clients[0].apply_text(&push.text());
    cp.on_reply("a", &r);
    assert_eq!(cp.converged(), 1);
    let versions: Vec<u64> = clients.iter().map(ConfigClient::version).collect();
    assert_eq!(versions, vec![2, 1, 1]);
    // `b` still sends to 10.0.0.2 (removed): a connect failure that a retry
    // covers; that is why removal also needs the endpoint to drain.
    assert!(clients[1].current().unwrap().clusters["inventory"]
        .endpoints
        .contains(&"10.0.0.2:80".to_string()));
}

#[test]
fn rotating_the_mesh_key_in_one_step_refuses_traffic_and_staging_it_does_not() {
    let naive = rotation_drill(false);
    let staged = rotation_drill(true);
    assert!(naive.refused > 0);
    assert_eq!(naive.by_reason, vec![("unknown_key", naive.refused)]);
    assert_eq!(staged.refused, 0);
    assert_eq!(staged.requests, naive.requests);
}
