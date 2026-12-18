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

/// The worked examples' numbers (README "Worked examples", docs/algorithms.png).
#[test]
fn golden_numbers_quoted_in_the_readme() {
    let g = by_name();
    for row in g["impossibility"]["exhaustive_check"].as_array().unwrap() {
        if row["max_failures"].as_u64() > Some(0) {
            assert_eq!(row["exactly_once_delivery"], 0, "{row}");
        }
    }
    let four = &g["impossibility"]["exhaustive_check"][4];
    assert_eq!(
        (four["strategies"].as_u64(), four["executions"].as_u64()),
        (Some(32_768), Some(163_840))
    );
    assert_eq!(four["exactly_once_processing_with_dedupe"], 22_528);
    let w = &g["impossibility"]["send_once"];
    assert_eq!(
        w[0]["sender_saw"], w[1]["sender_saw"],
        "lost and ack-lost look the same"
    );

    let ip = g["idempotent_producer"];
    assert_eq!(ip["without_producer_id"]["log"], json!(["0:p-1", "1:p-1"]));
    assert_eq!(
        ip["failover"]["new_leader_rebuilds_producer_table"],
        "duplicate of offset 0, not written"
    );
    assert_eq!(
        ip["failover"]["new_leader_forgets_sequences"],
        "written at offset 1"
    );
    assert_eq!(ip["acks_1_failover"]["lost_on_failover"], 1);
    assert_eq!(
        ip["zombie"]["old_instance_after_pause"],
        "fenced: the partition knows epoch 1"
    );
    assert_eq!(ip["zombie"]["read_committed"], json!(["2:p-1"]));

    let t = g["transactions"];
    assert_eq!(t["txn_1_open"]["read_committed"], json!([[], []]));
    assert_eq!(
        t["txn_1_open"]["high_watermark_and_lso"],
        json!([[1, 0], [2, 0]])
    );
    assert_eq!(
        t["txn_2_processor_crashed"]["new_instance_restarts_input_at"],
        3
    );
    assert_eq!(
        t["txn_3_coordinator_crashed_after_prepare"]["committed_input_offset"],
        5
    );
    assert_eq!(t["entries_visible_to_read_committed"], 5);

    let inbox = g["inbox"]["crash_between_ledger_commit_and_offset_commit"]
        .as_array()
        .unwrap();
    let totals: Vec<i64> = inbox
        .iter()
        .map(|r| r["ledger_total_cents"].as_i64().unwrap())
        .collect();
    assert_eq!(
        totals,
        vec![1200, 600, 600],
        "none, inbox, offset with output"
    );
    assert_eq!(
        g["inbox"]["inbox_in_separate_transaction"]["acct_1_cents"],
        200
    );
    assert_eq!(g["inbox"]["bounded_inbox_3_rows"]["acct_1_cents"], 600);

    let s = g["side_effects"];
    assert_eq!(s["card_without_key"]["charges"], 2);
    assert_eq!(
        s["card_with_key"]["charges"], 2,
        "one, plus one after the key expired"
    );
    assert_eq!(
        s["service_totals"],
        json!({"applied": 4, "card_cents": 1100, "card_charges": 4, "ledger_cents": 1100})
    );

    let r = g["rebalance"];
    assert_eq!(
        r["moves"],
        json!([{"from": "sink-1", "partition": 3, "to": "sink-2"}])
    );
    assert_eq!(r["state_stays_on_old_consumer"]["acct_3_cents"], 600);
    assert_eq!(r["state_moves_with_partition"]["acct_3_cents"], 400);
    assert_eq!(
        r["simulation_same_faults"]["consumer_local"]["duplicates"],
        86
    );
    assert_eq!(
        r["simulation_same_faults"]["with_partition"]["duplicates"],
        0
    );
}

/// The load test's numbers (README "Going deeper", docs/scaling.png).
#[test]
fn scale_numbers_quoted_in_the_readme() {
    let g = by_name();
    let lt = g["loadtest"];
    let rows = lt["strategies"].as_array().unwrap();
    let names: Vec<&str> = rows.iter().map(|r| r["name"].as_str().unwrap()).collect();
    assert_eq!(
        names,
        [
            "at-most-once",
            "at-least-once",
            "idempotent producer",
            "transactions, read_uncommitted sink",
            "transactions (Kafka-style EOS)",
            "at-least-once + inbox",
            "inbox, window 256 per partition",
            "inbox not moved on rebalance",
            "end to end: EOS + inbox + keys",
        ]
    );
    let col = |k: &str| {
        rows.iter()
            .map(|r| r[k].as_u64().unwrap())
            .collect::<Vec<_>>()
    };
    assert_eq!(rows[0]["payments"], 20_264);
    assert_eq!(col("losses"), vec![957, 0, 0, 0, 0, 0, 0, 0, 0]);
    assert_eq!(
        col("duplicates"),
        vec![38, 1430, 1004, 225, 41, 0, 642, 86, 0]
    );
    assert_eq!(
        col("double_charges"),
        vec![210, 1630, 1200, 411, 224, 183, 834, 269, 0]
    );
    assert_eq!(rows[3]["aborted_applied"], 184);
    assert_eq!(rows[4]["fenced"], 1);
    let p50 = col("p50_us");
    assert!(
        p50[1] < 10_000 && p50[8] > 100_000,
        "transactions cost a commit interval: {p50:?}"
    );

    let win: Vec<u64> = lt["window_sweep"]
        .as_array()
        .unwrap()
        .iter()
        .map(|r| r["duplicates"].as_u64().unwrap())
        .collect();
    assert_eq!(win, vec![1249, 732, 642, 0, 0, 0]);
    let txn: Vec<u64> = lt["txn_interval_sweep"]
        .as_array()
        .unwrap()
        .iter()
        .map(|r| r["p50_us"].as_u64().unwrap() / 1000)
        .collect();
    assert_eq!(txn, vec![29, 139, 883]);
    let parts = lt["partition_sweep"].as_array().unwrap();
    assert!(
        parts[0]["not_applied_by_end"].as_u64() > Some(10_000),
        "one partition cannot keep up"
    );
    assert_eq!(parts[1]["not_applied_by_end"], 0);
    assert!(parts[3]["hottest_partition_load_pct"].as_f64() > Some(100.0));
    assert_eq!(lt["capacity"][1]["gib"], 10.3);
}
