//! Compare every scenario with its checked-in golden file.
//!
//! Author: Animesh Kumar Dubey

use crate::scenarios;
use serde_json::Value;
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
    assert_eq!(all.len(), 5);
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

/// Spot checks of the numbers the README and the diagrams quote, so a
/// changed golden file cannot silently change the lesson's text.
#[test]
fn golden_numbers_quoted_in_the_readme() {
    let all: std::collections::HashMap<_, _> = scenarios::all().into_iter().collect();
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
