//! Compare every scenario with its checked-in golden file, and pin the
//! claims the README and the diagrams make from them.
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

fn f(v: &Value) -> f64 {
    v.as_f64().unwrap_or_else(|| panic!("not a number: {v}"))
}

fn config<'a>(v: &'a Value, name: &str) -> &'a Value {
    v["configs"]
        .as_array()
        .unwrap()
        .iter()
        .find(|c| c["name"] == name)
        .unwrap_or_else(|| panic!("no config {name}"))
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

/// Example 1 and the run-all smoke check: four reads, one database read.
#[test]
fn read_path_claims() {
    let g = by_name();
    let rp = g["read_path"];
    let sources: Vec<&str> = rp["reads"]
        .as_array()
        .unwrap()
        .iter()
        .map(|r| r["source"].as_str().unwrap())
        .collect();
    assert_eq!(
        sources,
        ["db", "l1", "l2", "db", "l1", "l2", "l2", "l1", "l2"]
    );
    assert_eq!(rp["totals"]["db_reads"], 2);
    assert_eq!(rp["l2_owners"]["42"], json!([1, 2]));
}

/// Example 2: invalidation windows and the races.
#[test]
fn invalidation_claims() {
    let g = by_name();
    let inv = g["invalidation"];
    let b = &inv["broadcast"];
    assert_eq!(b["within_bound"], true);
    assert!(f(&b["delivered_window_ms"]["max"]) < 50.0, "{b}");
    assert!(f(&b["lost_message_window_ms"]) > 1_000.0);
    assert!(f(&b["lost_message_window_ms"]) <= f(&b["lost_message_bound_ms"]));
    assert_eq!(b["writer_window_ms"], 0);
    let race = &inv["slow_fill_race"];
    assert_eq!(race[0]["versioned"], true);
    assert_eq!(race[0]["stale_until_ms"], 0);
    assert!(
        f(&race[1]["stale_until_ms"]) > 9_000.0,
        "unversioned: stale until the TTL"
    );
    let l2 = &inv["l2_fill_race"];
    assert_eq!(l2[0]["l2_serves_version"], 2);
    assert_eq!(l2[1]["l2_serves_version"], 1);
    let ryw = &inv["read_your_writes"];
    assert_eq!(ryw[0]["writer_reads_version"], 2);
    assert_eq!(ryw[1]["writer_reads_version"], 1);
    assert_eq!(inv["reordered_messages"]["held_at_end"], 3);
}

/// Example 3: W-TinyLFU >= SLRU > LRU at every size and crawler share, and
/// the Mattson curve equals a real LRU exactly.
#[test]
fn admission_claims() {
    let g = by_name();
    let a = g["admission"];
    for row in a["by_size"].as_array().unwrap() {
        assert_eq!(row["mattson_equals_lru"], true);
        assert!(f(&row["w_tinylfu_pct"]) >= f(&row["slru_pct"]), "{row}");
        assert!(f(&row["slru_pct"]) > f(&row["lru_pct"]) + 3.0, "{row}");
    }
    let scan = a["scan_resistance_at_1000"].as_array().unwrap();
    let drop = |k: &str| f(&scan[0][k]) - f(&scan[2][k]);
    assert!(drop("lru_pct") > 10.0, "LRU loses to a 20% scan");
    let at_1000 = &a["by_size"][2];
    assert_eq!(at_1000["size"], 1_000);
    assert_eq!(at_1000["lru_pct"], 46.48);
    assert_eq!(at_1000["w_tinylfu_pct"], 55.61);
}

/// Example 4: the sizes chosen and the cluster memory.
#[test]
fn sizing_claims() {
    let g = by_name();
    let s = g["sizing"];
    assert_eq!(s["l1_size"], 1_000);
    assert_eq!(s["l2_size"], 60_000);
    assert!(f(&s["db_reads_per_s"]) <= f(&s["db_budget_per_s"]));
    for row in s["mattson_vs_lru_exact"].as_array().unwrap() {
        assert_eq!(row["mattson"], row["lru"]);
    }
    // Under Zipf each doubling adds about the same: no knee before the
    // trace runs out of distinct keys.
    let curve = s["l1_curve_instance_0"].as_array().unwrap();
    for row in &curve[..4] {
        assert!(f(&row["gain_from_doubling_pts"]) > 5.0, "{row}");
    }
}

/// Example 5: jitter spreads a mass expiry; negative caching in L2 cuts
/// database reads for missing ids to one per id.
#[test]
fn expiry_claims() {
    let g = by_name();
    let e = g["expiry"];
    let j = e["ttl_jitter_10000_keys_ttl_60s"].as_array().unwrap();
    assert_eq!(j[0]["peak_reloads_in_one_second"], 10_000);
    assert!(f(&j[1]["peak_reloads_in_one_second"]) < 1_000.0);
    let n = e["negative_caching_20000_reads_of_1000_missing_ids"]
        .as_array()
        .unwrap();
    assert_eq!(n[0]["db_reads"], 20_000);
    assert_eq!(n[2]["db_reads"], 1_000);
    for r in e["created_after_negative_entry"]["reads_after_write"]
        .as_array()
        .unwrap()
    {
        assert_eq!(r["found"], true, "{r}");
    }
}

/// Example 6 and the failure table: the ordering of the database spikes
/// and consistent hashing moving about 1/7 of the keys.
#[test]
fn l2_failure_claims() {
    let g = by_name();
    let l = g["l2_failure"];
    let spike = |name: &str| f(&config(l, name)["db_reads_per_s"][6]);
    let a = spike("L2 only, 1 copy, no coalescing");
    let b = spike("L2 only, 1 copy, coalescing");
    let c = spike("L1 + L2, 1 copy, coalescing");
    let d = spike("L1 + L2, 2 copies, coalescing");
    assert!(a > b && b > c && c > d, "{a} {b} {c} {d}");
    let r = &l["rebalance_100000_keys"];
    assert!(
        (f(&r["add_7th_node_moved_pct"]) - 100.0 / 7.0).abs() < 3.0,
        "{r}"
    );
    assert!(f(&r["hash_mod_6_to_7_moved_pct"]) > 80.0);
}

/// The load-test table: L1 cuts L2 traffic, not database reads; invalidation
/// cuts stale reads by orders of magnitude.
#[test]
fn loadtest_claims() {
    let g = by_name();
    let l = g["loadtest"];
    let l2_only = config(l, "L2 only");
    let lru = config(l, "L1 LRU + L2");
    let tiny = config(l, "L1 W-TinyLFU + L2");
    let ttl = config(l, "L1 W-TinyLFU + L2, TTL only");
    assert_eq!(l2_only["reads"], 999_198);
    let db = f(&l2_only["db_qps"]);
    for c in [lru, tiny, ttl] {
        assert!(
            (f(&c["db_qps"]) - db).abs() / db < 0.01,
            "L1 does not cut database reads: {}",
            c["name"]
        );
        assert!(f(&c["l2_requests_per_s"]) < 0.7 * f(&l2_only["l2_requests_per_s"]));
        assert!(f(&c["p50_us"]) < f(&l2_only["p50_us"]));
    }
    assert!(f(&tiny["l1_hit_pct"]) > f(&lru["l1_hit_pct"]) + 2.0);
    assert!(f(&tiny["l2_requests_per_s"]) < f(&lru["l2_requests_per_s"]));
    assert!(f(&ttl["stale_reads"]) > 100.0 * f(&tiny["stale_reads"]));
    assert!(f(&ttl["stale_max_ms"]) <= 11_000.0);
    assert!(f(&tiny["stale_max_ms"]) <= 11_000.0);
    assert_eq!(l2_only["stale_reads"], 0);
}
