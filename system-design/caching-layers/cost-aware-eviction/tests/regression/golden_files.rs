//! Compare every scenario with its golden file and pin the claims made from
//! them.
//!
//! Author: Animesh Kumar Dubey

use crate::scenarios;
use serde_json::{json, Value};
use std::path::PathBuf;

fn golden_dir() -> PathBuf {
    PathBuf::from(concat!(
        env!("CARGO_MANIFEST_DIR"),
        "/tests/regression/golden"
    ))
}

/// A committed golden file.
pub fn golden(name: &str) -> Value {
    let path = golden_dir().join(format!("{name}.json"));
    let text = std::fs::read_to_string(path).expect("golden file (run `make golden`)");
    serde_json::from_str(&text).expect("JSON")
}

pub fn list(v: &Value) -> &[Value] {
    v.as_array().expect("an array")
}

pub fn num(v: &Value) -> f64 {
    v.as_f64().unwrap_or_else(|| panic!("not a number: {v}"))
}

/// The row of `rows` whose `field` is `name`.
fn find<'a>(rows: &'a Value, field: &str, name: &str) -> &'a Value {
    let found = list(rows).iter().find(|r| r[field] == name);
    found.unwrap_or_else(|| panic!("no {field} {name}"))
}

#[test]
fn every_scenario_matches_its_golden_file() {
    let all = scenarios::all();
    for (name, actual) in &all {
        assert_eq!(
            actual,
            &golden(name),
            "{name}.json differs; run `make golden` only if the change is intended"
        );
    }
    let files = std::fs::read_dir(golden_dir()).expect("golden files");
    assert_eq!(files.count(), all.len(), "a golden file no scenario writes");
}

#[test]
fn step_by_step_claims() {
    let g = golden("step_by_step");
    let steps = |p: &str| find(&g["policies"], "policy", p)["steps"].clone();
    // On the read of F (the ninth) the three policies evict three ways.
    assert_eq!(steps("lru")[8]["evicted"], "C");
    let sieve = steps("sieve");
    assert_eq!(sieve[8]["evicted"], "C");
    assert_eq!(
        (&sieve[8]["hand"], &sieve[8]["queues"]["queue"]),
        (&json!("D"), &json!("F0 E0 D0 B0 A0"))
    );
    let s3 = steps("s3-fifo");
    assert_eq!(s3[8]["evicted"], "B");
    assert_eq!(s3[8]["queues"]["main"], "A0");
    // B comes back through the ghost queue into main.
    assert_eq!(
        (&s3[10]["hit"], &s3[10]["queues"]["main"]),
        (&json!(false), &json!("B0 A0"))
    );
}

#[test]
fn one_hit_claims() {
    let g = golden("one_hit_items");
    let held = |p: &str| num(&find(&g["policies"], "policy", p)["cache_held_by_one_offs_pct"]);
    assert!(held("lru") > 60.0 && held("gdsf") > 50.0);
    assert!(held("w-tinylfu") < 20.0 && held("s3-fifo") < 20.0 && held("sieve") < 30.0);
}

#[test]
fn equal_hit_ratio_and_a_different_database_bill() {
    let g = golden("value_of_a_hit");
    assert_eq!(g["by_hand"][0]["hit_pct"], g["by_hand"][1]["hit_pct"]);
    let tiny = find(&g["policies"], "policy", "w-tinylfu");
    let gdsf = find(&g["policies"], "policy", "gdsf");
    assert!((num(&tiny["hit_pct"]) - num(&gdsf["hit_pct"])).abs() < 0.2);
    assert!(num(&gdsf["db_minutes_spent"]) < 0.5 * num(&tiny["db_minutes_spent"]));
}

#[test]
fn size_and_inflation_claims() {
    let g = golden("size_and_inflation");
    let large = &g["one_large_or_ten_small"]["policies"];
    assert_eq!(find(large, "policy", "lru")["hit_pct"], 0.0);
    assert_eq!(find(large, "policy", "gdsf")["hit_pct"], 90.0);
    let best = |field: &str| {
        let rows = list(&g["what_to_optimise"]).iter();
        let top = rows.max_by(|a, b| num(&a[field]).total_cmp(&num(&b[field])));
        top.expect("rows")["policy"].clone()
    };
    assert_eq!(best("hit_pct"), "gdsf, cost = 1");
    assert_eq!(best("byte_hit_pct"), "s3-fifo");
    assert_eq!(best("db_time_saved_pct"), "gdsf, cost = database time");
    let runs = &g["stale_favourites"]["runs"];
    assert!(num(&runs[0]["hit_pct_per_phase"][4]) > 50.0);
    assert!(num(&runs[1]["hit_pct_per_phase"][4]) < 10.0);
}

#[test]
fn sieve_holds_on_to_old_favourites() {
    let g = golden("failure");
    let left = |p: &str| {
        let row = find(&g["popularity_shift"]["policies"], "policy", p);
        num(&row["old_favourites_in_memory"][3])
    };
    assert!(left("sieve") > 1_000.0);
    assert!(left("lru") < 100.0 && left("s3-fifo") < 100.0);
}

#[test]
fn flash_claims() {
    let g = golden("flash_tier");
    let run = |policy: &str, rule: &str, budget: bool| {
        let rows = list(&g["runs"]).iter();
        let mut found =
            rows.filter(|r| r["policy"] == policy && r["rule"] == rule && r["budget"] == budget);
        found.next().expect("a run").clone()
    };
    for p in ["lru", "s3-fifo", "gdsf"] {
        let (all, first) = (run(p, "all", false), run(p, "reject-first", false));
        assert!(num(&first["written_mb"]) < 0.45 * num(&all["written_mb"]));
        assert!(num(&first["hit_pct"]) > num(&all["hit_pct"]) + 2.0);
        assert!(num(&run(p, "reread", false)["written_mb"]) < 50.0);
        // The budget holds, plus the one hour it may start with.
        let budget = run(p, "all", true);
        assert!(num(&budget["drive_writes_per_day"]) < 3.1);
        // It lets small items through and refuses large ones.
        assert!(num(&budget["hit_pct"]) > num(&all["hit_pct"]));
        assert!(num(&budget["byte_hit_pct"]) < num(&all["byte_hit_pct"]));
    }
}

#[test]
fn loadtest_claims() {
    let g = golden("loadtest");
    let cell = |workload: &str, share: u64, policy: &str| {
        let rows = list(&g["cells"]).iter();
        let mut found = rows.filter(|c| {
            c["workload"] == workload
                && c["memory_pct_of_catalogue"] == share
                && c["policy"] == policy
        });
        found.next().expect("a cell").clone()
    };
    let hit = |w: &str, share, p: &str| num(&cell(w, share, p)["hit_pct"]);
    // Where the newer policies win, and where they lose.
    assert!(hit("one-hit heavy", 1, "s3-fifo") > 1.8 * hit("one-hit heavy", 1, "lru"));
    assert!(hit("shifting popularity", 10, "sieve") < hit("shifting popularity", 10, "lru") - 6.0);
    for p in ["w-tinylfu", "sieve", "s3-fifo"] {
        assert!(
            hit("read twice", 10, p) < hit("read twice", 10, "lru") - 17.0,
            "{p}"
        );
    }
    assert!(hit("zipf", 10, "gdsf") < hit("zipf", 10, "sieve"));
    let bytes = |p: &str| num(&cell("mixed sizes and costs", 10, p)["byte_hit_pct"]);
    assert!(bytes("gdsf") < bytes("lru") - 7.0);
    for c in list(&g["cells"]) {
        let locks = num(&c["exclusive_locks_per_100_hits"]);
        let fifo = c["policy"] == "sieve" || c["policy"] == "s3-fifo";
        assert_eq!(locks, if fifo { 0.0 } else { 100.0 }, "{c}");
    }
}
