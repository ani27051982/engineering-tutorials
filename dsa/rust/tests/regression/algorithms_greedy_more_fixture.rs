//! `algorithms/greedy.json`: activity selection (original indices),
//! fractional knapsack (float, tolerance 1e-6), Huffman codes (canonical
//! tie-break, codes and total bits) and job sequencing (profit, count and
//! schedule). `"error"` means the call must return `Err`.
//!
//! Author: Animesh Kumar Dubey

use crate::support::{error, field, int, ints, list, load, result, text};
use dsa::algorithms::greedy::activityselection::activity_selection;
use dsa::algorithms::greedy::fractionalknapsack::fractional_knapsack;
use dsa::algorithms::greedy::huffmancoding::{huffman_codes, huffman_total_bits};
use dsa::algorithms::greedy::jobsequencing::job_sequencing;
use serde_json::{json, Value};

/// `[[a, b], ...]` as a list of pairs.
fn pairs(value: &Value) -> Vec<(i64, i64)> {
    value
        .as_array()
        .expect("a list of pairs")
        .iter()
        .map(|pair| {
            let pair = ints(pair);
            (pair[0], pair[1])
        })
        .collect()
}

#[test]
fn activity_selection_fixture() {
    let fixture = load("algorithms/greedy.json");
    let cases = list(&fixture, "activity_selection");
    assert!(!cases.is_empty());
    for case in cases {
        let name = text(field(case, "name"));
        let activities = pairs(field(case, "activities"));
        let got = result(activity_selection(&activities));
        assert_eq!(&got, field(case, "expected"), "activity_selection/{name}");
    }
}

#[test]
fn fractional_knapsack_fixture() {
    let fixture = load("algorithms/greedy.json");
    let cases = list(&fixture, "fractional_knapsack");
    assert!(!cases.is_empty());
    for case in cases {
        let name = text(field(case, "name"));
        let weights = ints(field(case, "weights"));
        let values = ints(field(case, "values"));
        let capacity = int(field(case, "capacity"));
        let got = fractional_knapsack(&weights, &values, capacity);
        match field(case, "expected").as_f64() {
            Some(expected) => {
                let got = got.unwrap_or_else(|e| panic!("fractional_knapsack/{name}: {e}"));
                assert!(
                    (got - expected).abs() <= 1e-6,
                    "fractional_knapsack/{name}: {got} vs {expected}"
                );
            }
            None => assert!(
                got.is_err(),
                "fractional_knapsack/{name}: expected an error"
            ),
        }
    }
}

#[test]
fn huffman_fixture() {
    let fixture = load("algorithms/greedy.json");
    let cases = list(&fixture, "huffman");
    assert!(!cases.is_empty());
    for case in cases {
        let name = text(field(case, "name"));
        let table: Vec<(String, i64)> = list(case, "frequencies")
            .iter()
            .map(|entry| (text(&entry[0]).to_string(), int(&entry[1])))
            .collect();
        let freqs: Vec<(&str, i64)> = table.iter().map(|(s, f)| (s.as_str(), *f)).collect();
        let codes = match huffman_codes(&freqs) {
            Ok(codes) => json!(codes
                .iter()
                .map(|(symbol, code)| json!([symbol, code]))
                .collect::<Vec<_>>()),
            Err(_) => error(),
        };
        let total = match huffman_total_bits(&freqs) {
            Ok(bits) => Value::from(u64::try_from(bits).expect("fits in u64")),
            Err(_) => error(),
        };
        assert_eq!(&codes, field(case, "codes"), "huffman/{name}: codes");
        assert_eq!(
            &total,
            field(case, "total_bits"),
            "huffman/{name}: total_bits"
        );
    }
}

#[test]
fn job_sequencing_fixture() {
    let fixture = load("algorithms/greedy.json");
    let cases = list(&fixture, "job_sequencing");
    assert!(!cases.is_empty());
    for case in cases {
        let name = text(field(case, "name"));
        let owned: Vec<(String, i64, i64)> = list(case, "jobs")
            .iter()
            .map(|job| (text(&job[0]).to_string(), int(&job[1]), int(&job[2])))
            .collect();
        let jobs: Vec<(&str, i64, i64)> = owned
            .iter()
            .map(|(id, d, p)| (id.as_str(), *d, *p))
            .collect();
        let got = match job_sequencing(&jobs) {
            Ok(plan) => json!({
                "profit": plan.profit,
                "count": plan.count,
                "schedule": plan.schedule,
            }),
            Err(_) => error(),
        };
        assert_eq!(&got, field(case, "expected"), "job_sequencing/{name}");
    }
}
