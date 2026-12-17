//! Compare every scenario with its checked-in golden file.
//!
//! Author: Animesh Kumar Dubey

use crate::scenarios;
use serde_json::Value;
use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::OnceLock;

/// Every scenario, run once and shared by the tests below (the load-test
/// simulation is the slow one).
fn scenarios_all() -> Vec<(&'static str, Value)> {
    static ALL: OnceLock<Vec<(&'static str, Value)>> = OnceLock::new();
    ALL.get_or_init(scenarios::all).clone()
}

fn golden_dir() -> PathBuf {
    PathBuf::from(env!("CARGO_MANIFEST_DIR"))
        .join("tests")
        .join("regression")
        .join("golden")
}

#[test]
fn every_scenario_matches_its_golden_file() {
    let all = scenarios_all();
    assert_eq!(all.len(), 11);
    for (name, actual) in all {
        let path = golden_dir().join(format!("{name}.json"));
        let text = std::fs::read_to_string(&path)
            .unwrap_or_else(|e| panic!("{}: {e} (run `make golden`)", path.display()));
        let expected: Value = serde_json::from_str(&text).unwrap();
        assert_eq!(actual, expected, "{name}.json differs from the scenario; run `make golden` only if the change is intended");
    }
}

#[test]
fn no_stray_golden_files() {
    let names: Vec<String> = scenarios_all()
        .iter()
        .map(|(n, _)| format!("{n}.json"))
        .collect();
    for entry in std::fs::read_dir(golden_dir()).unwrap() {
        let file = entry.unwrap().file_name().into_string().unwrap();
        assert!(
            names.contains(&file),
            "{file} is not produced by any scenario"
        );
    }
}

/// The properties the README draws conclusions from, checked on the
/// golden data itself so a regenerated file cannot quietly contradict the
/// text.
#[test]
fn golden_data_supports_the_readme() {
    let all: HashMap<_, _> = scenarios_all().into_iter().collect();

    // R + W > N decides freshness under a strict quorum, in every cell.
    for row in all["quorum"]["freshness_strict_quorum"].as_array().unwrap() {
        assert_eq!(row["fresh"], row["r_plus_w_gt_n"], "{row}");
    }
    // ...but a sloppy quorum can read stale data with R = W = 2.
    let sloppy = &all["quorum"]["sloppy_quorum"];
    assert_eq!(
        sloppy["read_before_handoff"]["values"],
        serde_json::json!(["v1"])
    );
    assert_eq!(
        sloppy["read_after_handoff"]["values"],
        serde_json::json!(["v2"])
    );

    // Consistent hashing moves far fewer keys than hash mod N, and only to
    // the new node.
    let add = &all["ring"]["add_sixth_node"];
    assert!(
        add["moved_consistent_hash"].as_u64().unwrap() * 4
            < add["moved_hash_mod_n"].as_u64().unwrap()
    );
    assert_eq!(add["moved_to_other_nodes"], 0);
    // More virtual nodes, better balance.
    let balance: Vec<u64> = all["ring"]["balance_10000_keys"]
        .as_array()
        .unwrap()
        .iter()
        .map(|b| b["max_over_mean_pct"].as_u64().unwrap())
        .collect();
    assert!(balance[0] > balance[1] && balance[1] > balance[2]);

    // The cart conflict is detected and resolved.
    let vc = &all["vector_clocks"];
    assert_eq!(
        (vc["eggs_vs_bread"].as_str(), vc["merged_vs_eggs"].as_str()),
        (Some("concurrent"), Some("after"))
    );

    // Anti-entropy: repairs exactly what c missed; compares far fewer keys
    // than a full scan; a second sweep is one hash per pair.
    let ae = &all["anti_entropy"];
    let first = &ae["first_sweep"];
    assert_eq!(first["distinct_keys_repaired"], ae["updates_missed_by_c"]);
    assert!(
        first["keys_in_differing_leaves"].as_u64().unwrap() * 10
            < first["shared_keys"].as_u64().unwrap()
    );
    assert_eq!(
        ae["second_sweep"]["hashes_compared"],
        ae["second_sweep"]["pairs"]
    );
    assert_eq!(
        ae["wiped_node"]["keys_after_sweep"],
        ae["wiped_node"]["keys_before"]
    );
    // Deeper trees: more hashes, fewer keys to compare one by one.
    let depth: Vec<(u64, u64)> = ae["leaf_count_trade_off_a_vs_c"]
        .as_array()
        .unwrap()
        .iter()
        .map(|d| {
            (
                d["hashes_compared"].as_u64().unwrap(),
                d["keys_in_differing_leaves"].as_u64().unwrap(),
            )
        })
        .collect();
    assert!(depth.windows(2).all(|w| w[1].0 > w[0].0 && w[1].1 < w[0].1));
}

fn u(v: &Value) -> u64 {
    v.as_u64().unwrap_or_else(|| panic!("not a number: {v}"))
}

/// The same for the "Going deeper" section: storage engine, consistency
/// levels, failure detection, rebalancing and the load test.
#[test]
fn golden_data_supports_going_deeper() {
    let all: HashMap<_, _> = scenarios_all().into_iter().collect();

    // WAL: fsync per write loses nothing; group commit loses the unsynced
    // tail; a torn or corrupt last record is cut off, not applied.
    let cr = &all["storage_engine"]["crash_recovery"];
    assert_eq!(cr["fsync_every_write"]["keys_readable_after_recovery"], 5);
    assert_eq!(cr["group_commit"]["acknowledged_but_lost"], 1);
    assert_eq!(cr["torn_last_record"]["damage"], "torn");
    assert_eq!(cr["torn_last_record"]["keys_readable_after_recovery"], 5);
    assert_eq!(cr["flipped_bit_in_last_record"]["damage"], "checksum");
    // Tombstones survive the grace period, then go.
    let tg = &all["storage_engine"]["tombstone_grace"];
    assert_eq!(tg["within_grace"]["entries_for_key"], true);
    assert_eq!(tg["after_grace"]["entries_for_key"], false);

    // Stale reads are possible exactly when R + W <= N.
    for cell in all["consistency"]["stale_read_grid"].as_array().unwrap() {
        assert_eq!(
            cell["stale"],
            !cell["r_plus_w_gt_n"].as_bool().unwrap(),
            "{cell}"
        );
    }
    // With a replica down, ALL reads fail and the rest succeed.
    for row in all["consistency"]["one_replica_down"]["results"]
        .as_array()
        .unwrap()
    {
        assert_eq!(row["read"]["ok"], row["level"] != "all", "{row}");
    }

    // A short timeout is fooled by the pause; phi is not, but detects later.
    let d = all["failure_detector"]["detectors"].as_array().unwrap();
    assert!(u(&d[0]["false_suspicions"]) > 0);
    assert!(d[1..].iter().all(|r| r["false_suspicions"] == 0));
    assert!(u(&d[3]["detection_ms"]) > u(&d[1]["detection_ms"]));
    // Until the detector suspects the node, its copies are lost; after,
    // they become hints; anti-entropy repairs the lost ones.
    let routing = &all["failure_detector"]["routing"];
    assert_eq!(routing["writes_before_suspicion"]["copies_lost"], 10);
    assert_eq!(routing["writes_after_suspicion"]["copies_hinted"], 10);
    assert_eq!(routing["keys_missing_on_c_after_anti_entropy"], 0);

    // Rebalancing streams only what moves and loses nothing.
    let rb = &all["rebalance"];
    for step in ["after_add", "after_remove"] {
        assert_eq!(rb[step]["readable"], 1000);
        assert_eq!(rb[step]["copies"], 3000);
    }
    assert!(u(&rb["add_node"]["keys_streamed"]) < 3000 / 4);
    // Skew hurts, more on a big cluster; splitting the hot keys helps.
    let hk = &rb["hot_keys"];
    assert!(u(&hk["zipf"]["busiest_over_mean_pct"]) > u(&hk["uniform"]["busiest_over_mean_pct"]));
    assert!(
        u(&hk["zipf_top_10_split_16_ways"]["busiest_over_mean_pct"])
            < u(&hk["zipf"]["busiest_over_mean_pct"])
    );
    assert!(
        u(&hk["thirty_nodes"]["zipf"]) > 2 * u(&hk["thirty_nodes"]["zipf_top_10_split_16_ways"])
    );

    // The load test: only ONE/ONE reads stale data; ALL is the one that
    // fails requests while a replica is down; quorum reads are slower than
    // ONE reads; everything converges.
    let sims = all["load_test"]["simulation"].as_array().unwrap();
    let by = |n: &str| sims.iter().find(|s| s["name"] == n).unwrap();
    let (one, quorum, one_all, all_one) = (
        by("ONE / ONE"),
        by("QUORUM / QUORUM"),
        by("ONE / ALL"),
        by("ALL / ONE"),
    );
    assert!(u(&one["stale_reads"]) > 0);
    for s in [quorum, one_all, all_one] {
        assert_eq!(s["stale_reads"], 0, "{s}");
    }
    assert_eq!(one["failed"], 0);
    assert_eq!(quorum["failed"], 0);
    assert!(u(&all_one["failed"]) > 10 * u(&one_all["failed"]).max(1));
    assert!(u(&quorum["read_p99_us"]) > u(&one["read_p99_us"]));
    assert!(sims
        .iter()
        .all(|s| s["converged"] == true && s["false_suspicions"] == 0));
    // Storage: leveled writes more and wastes less space; without Bloom
    // filters reads touch far more blocks.
    let st = all["load_test"]["storage"].as_array().unwrap();
    assert!(u(&st[2]["write_amp_x100"]) > u(&st[0]["write_amp_x100"]));
    assert!(u(&st[2]["space_amp_x100"]) < u(&st[0]["space_amp_x100"]));
    assert!(u(&st[1]["read_amp_x100"]) > 2 * u(&st[0]["read_amp_x100"]));
}
