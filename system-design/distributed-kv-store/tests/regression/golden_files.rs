//! Compare every scenario with its checked-in golden file.
//!
//! Author: Animesh Kumar Dubey

use crate::scenarios;
use serde_json::Value;
use std::collections::HashMap;
use std::path::PathBuf;

fn golden_dir() -> PathBuf {
    PathBuf::from(env!("CARGO_MANIFEST_DIR"))
        .join("tests")
        .join("regression")
        .join("golden")
}

#[test]
fn every_scenario_matches_its_golden_file() {
    let all = scenarios::all();
    assert_eq!(all.len(), 6);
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
    let names: Vec<String> = scenarios::all()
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
    let all: HashMap<_, _> = scenarios::all().into_iter().collect();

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
