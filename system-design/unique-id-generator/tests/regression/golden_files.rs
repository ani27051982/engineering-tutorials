//! Compare every scenario with its checked-in golden file.
//!
//! Author: Animesh Kumar Dubey

use crate::scenarios;
use serde_json::Value;
use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::OnceLock;

/// Every scenario, run once for all the tests here (the load-test
/// simulation takes a few seconds in a debug build).
fn all() -> &'static [(&'static str, Value)] {
    static ALL: OnceLock<Vec<(&'static str, Value)>> = OnceLock::new();
    ALL.get_or_init(scenarios::all)
}

fn golden_dir() -> PathBuf {
    PathBuf::from(env!("CARGO_MANIFEST_DIR"))
        .join("tests")
        .join("regression")
        .join("golden")
}

#[test]
fn every_scenario_matches_its_golden_file() {
    assert_eq!(all().len(), 9);
    for (name, actual) in all() {
        let path = golden_dir().join(format!("{name}.json"));
        let text = std::fs::read_to_string(&path)
            .unwrap_or_else(|e| panic!("{}: {e} (run `make golden`)", path.display()));
        let expected: Value = serde_json::from_str(&text).unwrap();
        assert_eq!(actual, &expected, "{name}.json differs from the scenario; run `make golden` only if the change is intended");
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

/// Spot checks of the numbers the README and the diagrams quote, so a
/// changed golden file cannot silently change the lesson's text.
#[test]
fn golden_numbers_quoted_in_the_readme() {
    let all: HashMap<_, _> = all().iter().map(|(n, v)| (*n, v)).collect();
    let sf = &all["snowflake"];
    assert_eq!(sf["layout"]["ids_per_ms_per_worker"], 4096);
    assert_eq!(sf["layout"]["lifetime_days"], 25_451);
    assert_eq!(sf["burst"]["waited_ms"], 1);
    assert_eq!(sf["burst"]["first_after_wait"]["sequence"], 0);
    let trips = all["tickets"]["round_trips_by_segment_size"]
        .as_array()
        .unwrap();
    let by_size: Vec<(u64, u64)> = trips
        .iter()
        .map(|t| {
            (
                t["segment_size"].as_u64().unwrap(),
                t["round_trips"].as_u64().unwrap(),
            )
        })
        .collect();
    // One round trip per ID, plus the one prefetched segment still cached.
    assert_eq!(by_size[0], (1, 10_001));
    assert!(
        by_size.windows(2).all(|w| w[1].1 < w[0].1),
        "bigger segments, fewer round trips"
    );
}

/// Spot checks of the scale numbers the README's "Going deeper" section and
/// docs/scaling.png quote.
#[test]
fn scale_numbers_quoted_in_the_readme() {
    let all: HashMap<_, _> = all().iter().map(|(n, v)| (*n, v)).collect();
    let configs = all["loadtest"]["configs"].as_array().unwrap();
    assert_eq!(configs.len(), 4);
    for c in configs {
        assert_eq!(c["duplicates"], 0, "{}", c["name"]);
        assert_eq!(c["rollback_events"], 2, "{}", c["name"]);
    }
    let (one, four, sixteen, sticky) = (&configs[0], &configs[1], &configs[2], &configs[3]);
    assert!(one["peak_ids_per_s"].as_u64().unwrap() <= 256_000 * 101 / 100);
    assert!(one["failed"].as_u64().unwrap() > 0 && four["failed"] == 0 && sixteen["failed"] == 0);
    assert_eq!(sixteen["exhaustion_waits"], 0);
    assert!(sticky["exhaustion_waits"].as_u64().unwrap() > 200);
    // The hot client sends 40%, all of it to one node.
    assert!(sticky["busiest_node_pct"].as_u64().unwrap() >= 40);
    assert!(sixteen["busiest_node_pct"].as_u64().unwrap() < 10);
    assert!(one["p99_us"].as_u64().unwrap() > 100 * sixteen["p99_us"].as_u64().unwrap());

    let rb = all["rollback"]["strategies"].as_array().unwrap();
    let refused: Vec<u64> = rb
        .iter()
        .map(|s| s["refused_requests"].as_u64().unwrap())
        .collect();
    assert_eq!(refused, vec![33, 19, 0, 0], "refuse, wait, borrow, spare");
    assert!(rb.iter().all(|s| s["ids"] == s["distinct"]));

    let gc = &all["leases"]["gc_pause"];
    assert_eq!(gc["distinct"], 8);
    assert!(gc["a_last_timestamp_ms"].as_u64() < gc["fence_ms"].as_u64());
    assert!(gc["fence_ms"].as_u64() <= gc["c_first_timestamp_ms"].as_u64());
    assert_eq!(gc["without_fence_duplicates_of_100"], 100);
    assert_eq!(
        all["leases"]["consistency"]["stale_replica_workers"],
        serde_json::json!([0, 0])
    );

    let rows = all["fleet"]["ksort_by_skew"]["rows"].as_array().unwrap();
    assert_eq!(
        rows[0]["max_lag_ms"], 0,
        "no skew: sorted to the millisecond"
    );
    for r in rows {
        let spread = r["skew_spread_ms"].as_u64().unwrap();
        assert!(
            r["max_lag_ms"].as_u64().unwrap() <= 2 * spread,
            "lag is bounded by the skew"
        );
    }
    assert_eq!(all["fleet"]["failover"]["dc0_down_id_dc"], 1);
}
