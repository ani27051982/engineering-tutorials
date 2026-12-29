//! Compare every scenario with its checked-in golden file, and pin the
//! numbers the README and the diagrams quote.
//!
//! Author: Animesh Kumar Dubey

use crate::scenarios;
use serde_json::{json, Value};
use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::OnceLock;

/// Every scenario, run once for all the tests here.
fn all() -> &'static [(&'static str, Value)] {
    static ALL: OnceLock<Vec<(&'static str, Value)>> = OnceLock::new();
    ALL.get_or_init(scenarios::all)
}

fn by_name() -> HashMap<&'static str, &'static Value> {
    all().iter().map(|(n, v)| (*n, v)).collect()
}

fn golden_dir() -> PathBuf {
    PathBuf::from(env!("CARGO_MANIFEST_DIR"))
        .join("tests")
        .join("regression")
        .join("golden")
}

fn find<'a>(rows: &'a Value, key: &str, name: &str) -> &'a Value {
    rows.as_array()
        .unwrap()
        .iter()
        .find(|r| r[key] == name)
        .unwrap_or_else(|| panic!("no row {name}"))
}

#[test]
fn every_scenario_matches_its_golden_file() {
    assert_eq!(all().len(), 6);
    for (name, actual) in all() {
        let path = golden_dir().join(format!("{name}.json"));
        let text = std::fs::read_to_string(&path)
            .unwrap_or_else(|e| panic!("{}: {e} (run `make golden`)", path.display()));
        let expected: Value = serde_json::from_str(&text).unwrap();
        assert_eq!(
            actual, &expected,
            "{name}.json differs from the scenario; run `make golden` only if the change is intended"
        );
    }
}

#[test]
fn no_stray_golden_files() {
    let names: Vec<String> = all().iter().map(|(n, _)| format!("{n}.json")).collect();
    for entry in std::fs::read_dir(golden_dir()).unwrap() {
        let file = entry.unwrap().file_name().into_string().unwrap();
        assert!(
            names.contains(&file),
            "{file} is not produced by any scenario"
        );
    }
}

/// The worked examples' numbers (README "Worked examples", docs/algorithms.png).
#[test]
fn golden_numbers_quoted_in_the_readme() {
    let g = by_name();
    let id = g["identity"];
    assert_eq!(id["checks"][1]["result"], "refused: bad_signature");
    assert_eq!(id["rotation"][0]["refused"], 16);
    assert_eq!(id["rotation"][1]["refused"], 0);
    assert_eq!(id["rotation"][0]["requests"], 120);

    let cfg = g["config"];
    let results: Vec<&str> = cfg["client"]
        .as_array()
        .unwrap()
        .iter()
        .map(|s| s["result"].as_str().unwrap())
        .collect();
    assert_eq!(results[0], "ACK 1");
    assert_eq!(results[1], "ACK 2");
    assert!(results[2].starts_with("NACK 3 (keeps 2)"));
    assert_eq!(results[3], "stale 1 ignored (keeps 2)");
    assert!(results[4].starts_with("NACK 4 (keeps 2): delta base mismatch"));
    assert_eq!(results[5], "ACK 4");
    assert_eq!(
        (
            cfg["client"][0]["bytes"].as_u64(),
            cfg["client"][1]["bytes"].as_u64()
        ),
        (Some(571), Some(289))
    );
    assert_eq!(find(&cfg["fan_out"], "mode", "full")["bytes_total"], 2553);
    assert_eq!(
        find(&cfg["fan_out"], "mode", "incremental")["bytes_total"],
        1989
    );

    let r = g["routing"];
    let reqs = r["requests"].as_array().unwrap();
    assert_eq!(reqs[0]["trace"], "continued");
    assert_eq!(reqs[0]["trace_id"], "4bf92f3577b34da6a3ce929d0e0e4736");
    assert_eq!(reqs[6]["tries"][0], "10.0.1.2:8080 timeout (ejected)");
    assert_eq!(
        (reqs[8]["status"].as_u64(), reqs[8]["flag"].as_str()),
        (Some(504), Some("UT"))
    );
    assert_eq!(
        r["burst_summary"],
        json!({
            "burst_requests": 30, "burst_flags": {"URX": 5, "UO": 25}, "burst_tries": 46, "budget_refused": 25, "ejections": 2
        })
    );

    let l = g["lifecycle"];
    assert_eq!(
        (
            l["startup"][0]["app_restarts"].as_u64(),
            l["startup"][0]["serving_at_ms"].as_u64()
        ),
        (Some(1), Some(11200))
    );
    assert_eq!(l["startup"][1]["serving_at_ms"], 1900);
    assert_eq!(
        (
            l["shutdown"][0]["failed"].as_u64(),
            l["shutdown"][0]["refused_at_connect"].as_u64()
        ),
        (Some(6), Some(20))
    );
    assert_eq!(l["shutdown"][1]["failed"], 1);
    assert_eq!(l["shutdown"][2]["failed"], 0);
}

/// The cost and load-test numbers (README "Back-of-the-envelope", "Going
/// deeper", docs/scaling.png).
#[test]
fn golden_numbers_quoted_in_going_deeper() {
    let g = by_name();
    let t = g["topology"];
    let o = &t["latency_overhead"];
    assert_eq!(
        o[0],
        json!({"mode": "per-pod sidecar (L7)", "hops": 1, "p50_ms": 0.47, "p95_ms": 0.795, "p99_ms": 1.154})
    );
    assert_eq!(o[1]["p99_ms"], 5.152);
    assert_eq!(o[2]["p50_ms"], 0.114);
    assert_eq!(
        find(
            &t["topologies"],
            "name",
            "per-pod sidecar, whole mesh config"
        )["fleet_gb"],
        40.8
    );
    assert_eq!(
        find(&t["topologies"], "name", "node proxy (L4 only)")["fleet_gb"],
        1.25
    );
    assert_eq!(
        find(
            &t["topologies"],
            "name",
            "node proxy + waypoints for L7 services"
        )["mb_per_pod"],
        2.1
    );
    assert_eq!(
        t["control_plane_4_to_5_replicas"],
        json!({"sidecars": 1000, "moved_rendezvous": 184, "moved_hash_mod_n": 786})
    );
    assert_eq!(t["fleet"]["popular_callers"], 680);

    let lt = g["loadtest"];
    let full = find(&lt["rollout"], "name", "full push, whole mesh");
    let inc = find(&lt["rollout"], "name", "incremental, whole mesh");
    assert_eq!(
        (
            full["converge_p50_ms"].as_f64(),
            full["converge_p99_ms"].as_f64()
        ),
        (Some(1007.6), Some(1489.3))
    );
    assert_eq!(
        (
            inc["converge_p50_ms"].as_f64(),
            inc["converge_p99_ms"].as_f64()
        ),
        (Some(130.2), Some(158.3))
    );
    assert_eq!(
        (full["deploy_mb"].as_f64(), inc["deploy_mb"].as_f64()),
        (Some(436.52), Some(4.98))
    );
    let tr = &lt["traffic"];
    assert_eq!(
        find(tr, "name", "no retries, no outlier detection")["success_pct"],
        91.641
    );
    assert_eq!(find(tr, "name", "outlier detection")["success_pct"], 98.277);
    assert_eq!(
        find(tr, "name", "retries + outlier detection")["success_pct"],
        100.0
    );
    assert_eq!(
        find(tr, "name", "retries + outlier detection")["p95_ms"],
        7.9
    );
    assert_eq!(find(tr, "name", "retries (2, budget 20%)")["p95_ms"], 222.9);
    let st = &lt["storm"];
    assert_eq!(
        find(st, "name", "3 retries, no budget")["success_pct"],
        27.535
    );
    assert_eq!(
        find(st, "name", "3 retries, budget 20%")["success_pct"],
        72.757
    );
}
