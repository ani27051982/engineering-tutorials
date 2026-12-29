//! The deterministic scripts behind the regression golden files (the
//! lesson's worked examples).
//!
//! `cmd/golden` (`make golden`) writes their output to
//! `tests/regression/golden/`, `cmd/scenarios` prints it, and the regression
//! suite runs them again and compares. All three include this one file
//! (`#[path = ...] mod scenarios;`), so they can never drift apart.
//!
//! Author: Animesh Kumar Dubey

use serde_json::{json, Value};
use sidecar::config::{
    diff, encode, encode_delta, parse, Applied, Cluster, ConfigClient, Snapshot, Update,
};
use sidecar::controlplane::{deterministic_subset, reassignments, ControlPlane, Payload, PushMode};
use sidecar::cost::{compare_topologies, simulate_overhead, Mode};
use sidecar::identity::{rotation_drill, spiffe, AuthzPolicy, KeyRing};
use sidecar::lifecycle::{simulate_shutdown, simulate_startup, ExitPolicy, StartOrder};
use sidecar::outbound::{drive, Outbound, Outcome};
use sidecar::sim::{
    run_rollout, run_storm, run_traffic, standard_fleet, RolloutReport, TrafficReport,
};
use sidecar::trace::{IdGen, TraceContext};
use std::cell::Cell;
use std::sync::{Arc, Mutex};

/// Every golden file: (name without .json, content).
pub fn all() -> Vec<(&'static str, Value)> {
    vec![
        ("identity", identity()),
        ("config", config()),
        ("routing", routing()),
        ("lifecycle", lifecycle()),
        ("topology", topology()),
        ("loadtest", loadtest()),
    ]
}

fn verdict(keys: &KeyRing, token: &str, now: u64) -> String {
    match keys.verify(token, now) {
        Ok(p) => format!("ok: {} (key {})", p.identity, p.kid),
        Err(e) => format!("refused: {}", e.as_str()),
    }
}

/// Example 1: the identity header, the stand-in for mTLS. The orders
/// sidecar signs its SPIFFE id with the mesh key; the inventory sidecar
/// checks the signature, the key and the times, then the authz policy. A
/// key rotation done in one step refuses traffic; the staged one does not.
pub fn identity() -> Value {
    let keys = KeyRing::new("k1", b"worked-example-key");
    let orders = spiffe("shop", "orders");
    let token = keys.mint(&orders, 1_000, 60_000);
    let tampered = token.replace("sa/orders", "sa/payments");
    let other = KeyRing::new("k9", b"some other mesh").mint(&orders, 1_000, 60_000);
    let checks = vec![
        json!({"case": "valid token at t=2 s", "result": verdict(&keys, &token, 2_000)}),
        json!({"case": "identity edited to payments", "result": verdict(&keys, &tampered, 2_000)}),
        json!({"case": "signed by another mesh's key", "result": verdict(&keys, &other, 2_000)}),
        json!({"case": "at t=62.5 s (expired at 61 s, 2 s skew allowed)", "result": verdict(&keys, &token, 62_500)}),
        json!({"case": "at t=63.5 s", "result": verdict(&keys, &token, 63_500)}),
        json!({"case": "caller clock 5 s ahead (issued at 7 s, checked at 2 s)", "result": verdict(&keys, &keys.mint(&orders, 7_000, 60_000), 2_000)}),
        json!({"case": "no header", "result": "refused: missing (401 before the app sees it)"}),
    ];
    let policy = AuthzPolicy::allow("/inventory/", &[&orders])
        .and("/inventory/admin/", &[&spiffe("ops", "admin")]);
    let authz: Vec<Value> = [
        ("/inventory/items/42", orders.clone()),
        ("/inventory/admin/reindex", orders.clone()),
        ("/inventory/admin/reindex", spiffe("ops", "admin")),
        ("/inventory/items/42", spiffe("shop", "frontend")),
        ("/metrics-of-the-app", orders.clone()),
    ]
    .into_iter()
    .map(|(path, who)| {
        let r = match policy.check(path, &who) {
            Ok(rule) => format!("allowed by {rule}"),
            Err(rule) => format!("denied (403) by {rule}"),
        };
        json!({"path": path, "caller": who, "result": r})
    })
    .collect();
    let rotation: Vec<Value> = [false, true]
        .into_iter()
        .map(|staged| {
            let r = rotation_drill(staged);
            json!({
                "plan": r.plan,
                "requests": r.requests,
                "refused": r.refused,
                "by_reason": r.by_reason.iter().map(|(k, v)| json!({"reason": k, "count": v})).collect::<Vec<_>>(),
                "steps": r.steps.iter().map(|(t, s)| format!("{t} ms: {s}")).collect::<Vec<_>>(),
            })
        })
        .collect();
    json!({
        "token": token,
        "checks": checks,
        "authz": authz,
        "rotation": rotation,
    })
}

fn applied(a: &Applied) -> String {
    match a {
        Applied::Ack(v) => format!("ACK {v}"),
        Applied::Nack {
            kept,
            rejected,
            error,
        } => format!("NACK {rejected} (keeps {kept}): {error}"),
        Applied::Stale { kept, offered } => format!("stale {offered} ignored (keeps {kept})"),
        Applied::Lost { version } => format!("no answer to {version}"),
    }
}

fn shop(version: u64, inventory: &[&str]) -> Snapshot {
    let mut s = Snapshot::new(version)
        .with("/inventory/", Cluster::new("inventory", inventory))
        .with(
            "/pricing/",
            Cluster::new("pricing", &["10.0.2.1:8080", "10.0.2.2:8080"]),
        );
    s.version = version;
    s
}

/// Example 2: the config protocol, xDS-like. One sidecar receives a full
/// snapshot, a delta, a bad version (NACKed, the last good one stays), a
/// late replay (ignored) and a delta on the wrong base (NACKed, answered
/// with a full push). Then three sidecars, one scoped, and the bytes a full
/// and an incremental push send for one endpoint change.
pub fn config() -> Value {
    let v1 = shop(1, &["10.0.1.1:8080", "10.0.1.2:8080", "10.0.1.3:8080"]);
    let v2 = shop(2, &["10.0.1.1:8080", "10.0.1.2:8080", "10.0.1.4:8080"]);
    let mut bad = v2.clone();
    bad.version = 3;
    bad.routes.push(sidecar::config::Route {
        prefix: "/search/".into(),
        cluster: "search".into(),
    });
    let mut v4 = v2.clone();
    v4.version = 4;
    let stale_delta = diff(&v1, &v4);
    let mut c = ConfigClient::new();
    let mut steps = Vec::new();
    let mut step = |what: &str, text: String, c: &mut ConfigClient| {
        let r = c.apply_text(&text);
        steps.push(json!({"push": what, "bytes": text.len(), "result": applied(&r), "running": c.version()}));
    };
    step("full v1", encode(&v1), &mut c);
    step(
        "delta v1 -> v2 (endpoint .3 replaced by .4)",
        encode_delta(&diff(&v1, &v2)),
        &mut c,
    );
    step(
        "full v3 with a route to a cluster that does not exist",
        encode(&bad),
        &mut c,
    );
    step(
        "full v1 again (a late, reordered push)",
        encode(&v1),
        &mut c,
    );
    step(
        "delta v1 -> v4 (built on a base this sidecar no longer has)",
        encode_delta(&stale_delta),
        &mut c,
    );
    step(
        "full v4 (the control plane's answer to that NACK)",
        encode(&v4),
        &mut c,
    );
    let delta_text = encode_delta(&diff(&v1, &v2));

    // Three sidecars: two see the whole mesh, one is scoped to pricing.
    let mut out = Vec::new();
    for mode in [PushMode::Full, PushMode::Incremental] {
        let mut cp = ControlPlane::new(mode);
        let pods = ["orders-0", "orders-1", "checkout-0"];
        cp.subscribe("orders-0", None);
        cp.subscribe("orders-1", None);
        cp.subscribe("checkout-0", Some(&["pricing".to_string()]));
        let mut clients: Vec<ConfigClient> = pods.iter().map(|_| ConfigClient::new()).collect();
        let mut log = Vec::new();
        for (round, snap) in [
            shop(0, &["10.0.1.1:8080", "10.0.1.2:8080", "10.0.1.3:8080"]),
            shop(0, &["10.0.1.1:8080", "10.0.1.2:8080", "10.0.1.4:8080"]),
        ]
        .into_iter()
        .enumerate()
        {
            let version = cp.publish(snap);
            for (p, client) in pods.iter().zip(clients.iter_mut()) {
                match cp.push_for(p) {
                    Some(push) => {
                        let r = match &push.payload {
                            Payload::Full(s) => client.apply_full(s.clone()),
                            Payload::Delta(d) => client.apply_delta(d),
                        };
                        cp.on_reply(p, &r);
                        log.push(json!({
                            "version": version,
                            "pod": p,
                            "push": if push.is_full() { "full" } else { "delta" },
                            "bytes": push.bytes,
                            "result": applied(&r),
                        }));
                    }
                    None if round > 0 => log.push(json!({"version": version, "pod": p, "push": "none (scope unaffected)", "bytes": 0, "result": format!("still on {}", client.version())})),
                    None => {}
                }
            }
        }
        out.push(json!({
            "mode": if mode == PushMode::Full { "full" } else { "incremental" },
            "pushes": log,
            "bytes_total": cp.stats.bytes,
            "converged": cp.converged(),
        }));
    }
    // Control plane down: the sidecar keeps serving its last config.
    let down = json!({
        "control_plane": "down after version 4 was ACKed: the sidecar keeps version 4 and keeps routing with it",
        "route_/inventory/items/1": c.current().and_then(|s| s.route("/inventory/items/1")).map(|r| r.cluster.clone()),
        "endpoints": c.current().map(|s| s.clusters["inventory"].endpoints.clone()),
        "parse_check": matches!(parse(&delta_text), Ok(Update::Delta(_))),
    });
    json!({
        "delta_text": delta_text,
        "full_text_bytes": encode(&v2).len(),
        "client": steps,
        "acks": c.acks,
        "nacks": c.nacks,
        "stale": c.stale,
        "fan_out": out,
        "control_plane_down": down,
    })
}

/// Example 3: the outbound path on a scripted clock. Three inventory
/// endpoints; `.2` starts hanging. Retries move to another endpoint, three
/// consecutive failures eject `.2`, a POST is not retried after a timeout,
/// `.2` (healthy again) is back once the 10 s ejection ends, and a burst of failures runs into the retry
/// budget. Each request's trace id and flag are what the access log shows.
pub fn routing() -> Value {
    let mut c = Cluster::new(
        "inventory",
        &["10.0.1.0:8080", "10.0.1.1:8080", "10.0.1.2:8080"],
    );
    c.timeout_ms = 1_000;
    c.retry.per_try_timeout_ms = 250;
    c.retry.min_retries_per_s = 1;
    c.outlier.consecutive_errors = 3;
    c.outlier.base_ejection_ms = 10_000;
    let mut ob = Outbound::new(7).starting_at(0);
    ob.set_snapshot(Arc::new(Snapshot::new(1).with("/inventory/", c.clone())));
    let ob = Mutex::new(ob);
    let now = Cell::new(0u64);
    let ids = IdGen::new(42);
    let hanging = Cell::new(Some(".2:8080"));
    let all_fail = Cell::new(false);
    let all_hang = Cell::new(false);
    let mut log = Vec::new();
    let request = |label: &str,
                   method: &str,
                   incoming: Option<&str>,
                   at: u64,
                   log: &mut Vec<Value>| {
        now.set(at);
        let (ctx, continued) = ids.continue_or_start(incoming);
        let clock = || now.get();
        let mut sleep = |ms: u64| now.set(now.get() + ms);
        let mut send = |ep: &str, budget: u64| -> (Outcome, Option<u16>) {
            if all_fail.get() {
                now.set(now.get() + 2);
                return (Outcome::Status5xx, Some(503));
            }
            if all_hang.get() || hanging.get().is_some_and(|h| ep.ends_with(h)) {
                now.set(now.get() + budget);
                return (Outcome::Timeout, None);
            }
            now.set(now.get() + 3);
            (Outcome::Ok, Some(200))
        };
        let call = drive(&ob, &c, method, &clock, &mut sleep, &mut send);
        let status = match (call.reply, call.flag) {
            (Some(s), _) => s,
            (None, sidecar::outbound::Flag::UpstreamTimeout) => 504,
            (
                None,
                sidecar::outbound::Flag::NoHealthyUpstream | sidecar::outbound::Flag::NoConfig,
            ) => 503,
            (None, _) => 502,
        };
        let ejected = ob
            .lock()
            .unwrap()
            .cluster("inventory")
            .map_or(0, |s| s.ejected(now.get()));
        log.push(json!({
            "t_ms": at,
            "request": label,
            "method": method,
            "trace_id": ctx.trace_hex(),
            "trace": if continued { "continued" } else { "started here" },
            "tries": call.tries.iter().map(|t| format!("{} {}{}", t.endpoint, t.outcome.as_str(), if t.ejected { " (ejected)" } else { "" })).collect::<Vec<_>>(),
            "status": status,
            "flag": call.flag.as_str(),
            "duration_ms": now.get() - at,
            "stop": call.stop.map(|s| format!("{s:?}")),
            "ejected_now": ejected,
        }));
    };
    let incoming = TraceContext {
        trace_id: 0x4bf92f3577b34da6a3ce929d0e0e4736,
        span_id: 0x00f067aa0ba902b7,
        sampled: true,
    }
    .header();
    request(
        "GET /inventory/items/1 (from a traced client)",
        "GET",
        Some(&incoming),
        0,
        &mut log,
    );
    request("GET /inventory/items/2", "GET", None, 100, &mut log);
    for (i, t) in [200u64, 300, 400, 500, 600, 700].into_iter().enumerate() {
        request(
            &format!("GET /inventory/items/{}", 3 + i),
            "GET",
            None,
            t,
            &mut log,
        );
    }
    all_hang.set(true);
    request(
        "POST /inventory/reserve (not idempotent; every endpoint hangs)",
        "POST",
        None,
        2_000,
        &mut log,
    );
    all_hang.set(false);
    hanging.set(None);
    for (i, t) in [12_000u64, 12_100, 12_200].into_iter().enumerate() {
        request(
            &format!(
                "GET /inventory/items/{} (.2 healthy again, ejection over)",
                20 + i
            ),
            "GET",
            None,
            t,
            &mut log,
        );
    }
    // A burst: every endpoint answers 503 for 30 requests.
    all_fail.set(true);
    for i in 0..30u64 {
        request(
            &format!("GET /inventory/items/{} (all 503)", 100 + i),
            "GET",
            None,
            20_000 + i * 10,
            &mut log,
        );
    }
    let st = ob.lock().unwrap();
    let cs = st.cluster("inventory").unwrap();
    let burst: Vec<&Value> = log
        .iter()
        .filter(|l| l["t_ms"].as_u64().unwrap_or(0) >= 20_000)
        .collect();
    let summary = json!({
        "burst_requests": burst.len(),
        "burst_flags": {
            "URX": burst.iter().filter(|l| l["flag"] == "URX").count(),
            "UO": burst.iter().filter(|l| l["flag"] == "UO").count(),
        },
        "burst_tries": burst.iter().map(|l| l["tries"].as_array().map_or(0, Vec::len)).sum::<usize>(),
        "budget_refused": cs.budget.refused,
        "ejections": cs.ejections,
    });
    let keep: Vec<Value> = log
        .iter()
        .filter(|l| l["t_ms"].as_u64().unwrap_or(0) < 20_000)
        .cloned()
        .collect();
    let burst_sample: Vec<Value> = burst
        .iter()
        .take(2)
        .chain(burst.iter().skip(burst.len().saturating_sub(2)))
        .map(|v| (*v).clone())
        .collect();
    json!({
        "cluster": encode(&Snapshot::new(1).with("/inventory/", c.clone())),
        "requests": keep,
        "burst_first_and_last": burst_sample,
        "burst_summary": summary,
    })
}

/// Example 4: startup and shutdown ordering. The app that starts before its
/// sidecar has a config crash-loops; holding it until the sidecar is ready
/// does not. A sidecar that exits at SIGTERM breaks the requests still in
/// the app; one that drains until the app is done breaks none.
pub fn lifecycle() -> Value {
    let startup: Vec<Value> = [StartOrder::Concurrent, StartOrder::HoldAppUntilReady]
        .into_iter()
        .map(|o| {
            let r = simulate_startup(o, 1_500);
            json!({
                "order": r.order,
                "failed_calls": r.failed_calls,
                "app_restarts": r.app_restarts,
                "serving_at_ms": r.serving_at_ms,
                "events": r.events.iter().map(|(t, e)| format!("{t} ms: {e}")).collect::<Vec<_>>(),
            })
        })
        .collect();
    let shutdown: Vec<Value> = [
        ExitPolicy::Immediately,
        ExitPolicy::After(5_000),
        ExitPolicy::WhenAppDone { max_ms: 30_000 },
    ]
    .into_iter()
    .map(|p| {
        let r = simulate_shutdown(p);
        json!({
            "policy": r.policy,
            "failed": r.failed,
            "refused_at_connect": r.refused_at_connect,
            "completed": r.completed,
            "app_exit_ms": r.app_exit_ms,
            "sidecar_exit_ms": r.sidecar_exit_ms,
        })
    })
    .collect();
    json!({"startup": startup, "shutdown": shutdown})
}

/// Example 5: what a sidecar costs and the alternatives: latency per hop,
/// memory per pod and push fan-out for a sidecar per pod against a proxy
/// per node; spreading the control plane's work with rendezvous hashing;
/// and deterministic subsetting so each sidecar talks to a few backends.
pub fn topology() -> Value {
    let overhead: Vec<Value> = [Mode::Sidecar, Mode::NodeL4, Mode::NodeWithWaypoint]
        .into_iter()
        .flat_map(|m| [1u32, 3].into_iter().map(move |h| (m, h)))
        .map(|(m, h)| {
            let o = simulate_overhead(m, h, 10_000, 7);
            json!({"mode": o.mode, "hops": o.hops, "p50_ms": o.p50_ms, "p95_ms": o.p95_ms, "p99_ms": o.p99_ms})
        })
        .collect();
    let f = standard_fleet();
    let rows: Vec<Value> = compare_topologies(&f)
        .iter()
        .map(|r| {
            json!({
                "name": r.name,
                "proxies": r.proxies,
                "mb_per_proxy": r.mb_per_proxy,
                "mb_per_pod": r.mb_per_pod,
                "fleet_gb": r.fleet_gb,
                "push_receivers": r.push_receivers,
                "push_kb": r.push_kb,
                "blast_radius_pods": r.blast_radius_pods,
                "upgrade_restarts_pods": r.upgrade_restarts_pods,
                "keys_per_proxy": r.keys_per_proxy,
                "l7_everywhere": r.l7_everywhere,
            })
        })
        .collect();
    let pods: Vec<String> = (0..1_000).map(|i| format!("pod-{i}")).collect();
    let cps = |n: usize| (0..n).map(|i| format!("istiod-{i}")).collect::<Vec<_>>();
    let (rv, md) = reassignments(&pods, &cps(4), &cps(5));
    let backends: Vec<String> = (0..12).map(|i| format!("inventory-{i}")).collect();
    let subsets: Vec<Value> = (0..6)
        .map(|c| json!({"client": c, "subset": deterministic_subset(&backends, c, 4)}))
        .collect();
    let mut load = vec![0u32; backends.len()];
    for c in 0..300 {
        for b in deterministic_subset(&backends, c, 4) {
            load[backends.iter().position(|x| *x == b).unwrap()] += 1;
        }
    }
    json!({
        "fleet": {
            "pods": f.pods,
            "nodes": f.nodes,
            "services": f.services,
            "l7_services": f.l7_services,
            "full_config_bytes": f.full_config_bytes,
            "scoped_config_bytes": f.scoped_config_bytes,
            "delta_bytes": f.delta_bytes,
            "popular_callers": f.popular_callers,
        },
        "latency_overhead": overhead,
        "topologies": rows,
        "control_plane_4_to_5_replicas": {
            "sidecars": pods.len(),
            "moved_rendezvous": rv,
            "moved_hash_mod_n": md,
        },
        "subsetting_12_backends_k4": {
            "first_clients": subsets,
            "clients_per_backend_for_300_clients": load,
        },
    })
}

fn rollout_json(r: &RolloutReport) -> Value {
    json!({
        "name": r.name,
        "config_kb": r.config_kb,
        "affected": r.affected,
        "full_pushes": r.full_pushes,
        "delta_pushes": r.delta_pushes,
        "deploy_mb": r.deploy_mb,
        "link_busy_ms": r.link_busy_ms,
        "converge_p50_ms": r.converge_p50_ms,
        "converge_p99_ms": r.converge_p99_ms,
        "converge_max_ms": r.converge_max_ms,
        "cold_p50_ms": r.cold_p50_ms,
        "cold_p99_ms": r.cold_p99_ms,
        "cold_mb": r.cold_mb,
        "nacks": r.nacks,
    })
}

fn traffic_json(r: &TrafficReport, by_second: bool) -> Value {
    let mut v = json!({
        "name": r.name,
        "requests": r.requests,
        "success_pct": r.success_pct,
        "p50_ms": r.p50_ms,
        "p95_ms": r.p95_ms,
        "p99_ms": r.p99_ms,
        "tries_per_request": r.tries_per_request,
        "retries": r.retries,
        "budget_refused": r.budget_refused,
        "ejections": r.ejections,
        "bad_tries_pct": r.bad_tries_pct,
        "sidecars_ejected": r.sidecars_ejected,
        "detect_p50_ms": r.detect_p50_ms,
        "detect_p99_ms": r.detect_p99_ms,
    });
    if by_second {
        v["success_by_second"] = json!(r.success_by_second);
    }
    v
}

/// Example 6: the `make load-test` simulation (1,000 pods, a rollout, one
/// bad endpoint, a retry storm).
pub fn loadtest() -> Value {
    let (mesh, p, rollout) = run_rollout();
    let (w, traffic) = run_traffic();
    let (sw, storm) = run_storm();
    json!({
        "mesh": {
            "pods": mesh.pods,
            "services": mesh.services,
            "deps_per_service": mesh.deps_per_service,
            "changes": p.changes,
            "change_every_ms": p.change_every_ms,
            "control_plane_cores": p.cores,
            "debounce_ms": p.debounce_ms,
        },
        "rollout": rollout.iter().map(rollout_json).collect::<Vec<_>>(),
        "traffic_workload": {
            "pods": w.pods,
            "rate_per_pod": w.rate_per_pod,
            "duration_ms": w.duration_ms,
            "endpoints": w.endpoints,
            "bad": w.bad,
            "bad_from_ms": w.bad_from_ms,
        },
        "traffic": traffic.iter().map(|r| traffic_json(r, true)).collect::<Vec<_>>(),
        "storm_workload": {
            "bad": sw.bad,
            "capacity_per_s": sw.capacity_per_s,
            "duration_ms": sw.duration_ms,
        },
        "storm": storm.iter().map(|r| traffic_json(r, true)).collect::<Vec<_>>(),
    })
}
