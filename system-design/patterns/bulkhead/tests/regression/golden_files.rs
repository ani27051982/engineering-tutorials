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
    assert_eq!(all().len(), 8);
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
    let sizing = g["sizing"];
    assert_eq!(sizing["fixed_limits"], json!({"A": 13, "B": 16, "C": 7}));
    assert_eq!(sizing["threads_per_worker"], 36);
    assert_eq!(
        sizing["pooling_0_1pct"],
        json!({"four_pools_10_erlangs_each": 84, "one_pool_40_erlangs": 60})
    );
    for row in sizing["erlang_b_check_10_erlangs"].as_array().unwrap() {
        let (theory, sim) = (
            row["erlang_b_pct"].as_f64().unwrap(),
            row["simulated_pct"].as_f64().unwrap(),
        );
        assert!(
            (theory - sim).abs() < 0.5,
            "Erlang B and the simulation agree: {row}"
        );
    }

    let shuffle = g["shuffle"];
    let first = &shuffle["overlap_math"][0];
    assert_eq!(
        (first["workers"].as_u64(), first["shard"].as_u64()),
        (Some(8), Some(2))
    );
    assert_eq!(first["combinations"], "28");
    assert_eq!(first["p_any_overlap_pct"], 46.43);
    let poison = shuffle["poison_tenant_on_8_workers"]["layouts"]
        .as_array()
        .unwrap();
    let lost: Vec<u64> = poison
        .iter()
        .map(|p| p["all_workers_lost"].as_u64().unwrap())
        .collect();
    assert_eq!(lost, vec![99, 24, 5], "none, cells, shuffle shards");
    assert_eq!(shuffle["big_fleet"]["full_overlaps_with_tenant_0"], 0);
    assert_eq!(shuffle["directory"]["moves_to_rebalance"], 20);
    assert_eq!(shuffle["directory"]["hash_mod_moves_4_to_5"], 87);

    let c = g["consistency"];
    assert_eq!(c["read_then_write"]["calls_running"], 41);
    assert_eq!(c["compare_and_set"]["granted"], 40);
    assert_eq!(
        c["local_limits"]["after_scale_out_to_8_with_stale_count"],
        80
    );

    let tp = g["thread_pool"];
    assert_eq!(
        tp["payments"]["while_hung"],
        json!({"active": 2, "queued": 3, "rejected": 3})
    );
    assert_eq!(tp["catalog_while_payments_hung"], "sku-1 in stock");

    let limiters = g["adaptive"]["limiters"].as_array().unwrap();
    let overload_p50 = |name: &str| {
        limiters.iter().find(|l| l["limiter"] == name).unwrap()["phases"][1]["p50_us"]
            .as_u64()
            .unwrap()
    };
    assert!(overload_p50("gradient") < overload_p50("fixed 100") / 2);
    assert!(overload_p50("gradient") < overload_p50("aimd, timeouts only") / 4);
    assert!(overload_p50("gradient, long average at full speed") > 4 * overload_p50("gradient"));
}

/// The load test's numbers (README "Going deeper", docs/scaling.png).
#[test]
fn scale_numbers_quoted_in_the_readme() {
    let g = by_name();
    let configs = g["loadtest"]["configs"].as_array().unwrap();
    let names: Vec<&str> = configs
        .iter()
        .map(|c| c["name"].as_str().unwrap())
        .collect();
    assert_eq!(
        names,
        [
            "no bulkhead",
            "fixed per dependency",
            "adaptive (gradient)",
            "adaptive + shuffle shards"
        ]
    );
    let pct = |i: usize| configs[i]["healthy_success_pct"].as_f64().unwrap();
    assert!(pct(0) < 60.0 && pct(1) > 90.0 && pct(2) > 90.0 && pct(3) > 98.0);
    let affected: Vec<u64> = configs
        .iter()
        .map(|c| c["tenants_affected"].as_u64().unwrap())
        .collect();
    assert_eq!(affected, vec![99, 99, 99, 5]);
    assert_eq!(configs[0]["rejected"], 0);
    assert!(configs[0]["p99_us"].as_u64() > Some(900_000));
    assert!(configs[3]["p99_us"].as_u64() < Some(100_000));

    let rows = g["tenants"]["load_test_workload"].as_array().unwrap();
    for r in rows
        .iter()
        .filter(|r| r["name"].as_str().unwrap().contains("tenant cap"))
    {
        assert_eq!(r["tenants_affected"], 0, "{}", r["name"]);
        assert_eq!(r["healthy_success_pct"], 100.0, "{}", r["name"]);
    }
}
