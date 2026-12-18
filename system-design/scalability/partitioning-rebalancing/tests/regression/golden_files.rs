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

#[test]
fn every_scenario_matches_its_golden_file() {
    assert_eq!(all().len(), 7);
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

fn row<'a>(rows: &'a Value, key: &str, name: &str) -> &'a Value {
    rows.as_array()
        .unwrap()
        .iter()
        .find(|r| r[key] == name)
        .unwrap_or_else(|| panic!("no row {name}"))
}

/// The placement comparison (README "Worked examples" 1, docs/algorithms.png).
#[test]
fn golden_numbers_schemes() {
    let g = by_name();
    let rows = &g["schemes"]["rows"];
    let m = row(rows, "scheme", "hash mod N");
    assert!(m["moved_on_add_pct"].as_f64().unwrap() > 79.0);
    let ring1 = row(rows, "scheme", "consistent hashing, 1 point per node");
    assert!(ring1["skew_max_over_mean"].as_f64().unwrap() > 2.0);
    let fixed = row(rows, "scheme", "fixed 256 partitions");
    assert!((fixed["moved_on_add_pct"].as_f64().unwrap() - 20.0).abs() < 1.0);
    assert_eq!(
        g["schemes"]["fixed_partitions_add_node"]["partitions_moved"],
        51
    );
}

/// The online move (README "Worked examples" 3, docs/algorithms.png).
#[test]
fn golden_numbers_online_move() {
    let g = by_name();
    let f = &g["online_move"]["fenced"];
    assert_eq!(f["acknowledged_write_lost"], false);
    assert_eq!(
        f["requests"][1]["reply"],
        "503 TRY_AGAIN (partition frozen for a move)"
    );
    assert_eq!(f["requests"][3]["reply"], "421 MOVED (leader n1, epoch 2)");
    let u = &g["online_move"]["unfenced_bug"];
    assert_eq!(u["acknowledged_write_lost"], true);
    assert_eq!(u["value_after_every_node_refreshed"], "v3");
}

/// The triggers (README "Worked examples" 4).
#[test]
fn golden_numbers_triggers() {
    let g = by_name();
    let t = &g["triggers"];
    assert_eq!(t["node_added"][0]["replicas_moved"], 25);
    assert_eq!(t["node_added"][1]["replicas_moved"], 73);
    assert_eq!(t["node_failed"]["re_replication_moves"], 32);
    assert_eq!(t["node_drained"]["replicas_after"], 0);
    assert_eq!(
        t["hot_spot"]["noise_only_30_windows"]["with_hysteresis"]["actions"],
        0
    );
}

/// The load test (README "Going deeper", docs/scaling.png).
#[test]
fn golden_numbers_loadtest() {
    let g = by_name();
    let reports = &g["loadtest"]["reports"];
    let unthrottled = row(reports, "name", "minimal moves, unthrottled");
    let throttled = row(reports, "name", "minimal moves, throttled 32 MiB/s");
    let modn = row(reports, "name", "mod-N placement, throttled");
    let unfenced = row(reports, "name", "throttled, flip NOT fenced (bug)");
    assert!(
        unthrottled["p99_during_add_ms"].as_f64().unwrap()
            > 5.0 * throttled["p99_during_add_ms"].as_f64().unwrap()
    );
    assert_eq!(throttled["add_moves"], 25);
    assert_eq!(modn["add_moves"], 73);
    for r in [unthrottled, throttled, modn] {
        assert_eq!(
            (r["lost_writes"].as_u64(), r["stale_reads"].as_u64()),
            (Some(0), Some(0)),
            "{}",
            r["name"]
        );
    }
    assert!(unfenced["lost_writes"].as_u64().unwrap() > 0);
    assert_eq!(
        g["loadtest"]["workload"]["node_added_at_s"].clone(),
        json!(20)
    );
    assert_eq!(g["loadtest"]["workload"]["node_killed_at_s"], json!(40));
}
