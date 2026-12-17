//! `algorithms/divideandconquer.json`: inversion counting with merge sort,
//! quickselect (k is 1-based), closest pair (squared distance) and
//! Strassen. `"error"` means the call must return `Err`.
//!
//! Author: Animesh Kumar Dubey

use crate::support::{field, int, ints, list, load, result, text};
use dsa::algorithms::divideandconquer::closestpair::closest_pair;
use dsa::algorithms::divideandconquer::mergesort::merge_sort_count_inversions;
use dsa::algorithms::divideandconquer::quickselect::quickselect;
use dsa::algorithms::divideandconquer::strassen::strassen;
use serde_json::Value;

/// A JSON list of integer lists.
fn rows(value: &Value) -> Vec<Vec<i64>> {
    value
        .as_array()
        .expect("a list of lists")
        .iter()
        .map(ints)
        .collect()
}

#[test]
fn inversions_fixture() {
    let fixture = load("algorithms/divideandconquer.json");
    let cases = list(&fixture, "inversions");
    assert!(!cases.is_empty());
    for case in cases {
        let name = text(field(case, "name"));
        let array = ints(field(case, "array"));
        let got = merge_sort_count_inversions(&array);
        assert_eq!(
            got.sorted,
            ints(field(case, "sorted")),
            "inversions/{name}: sorted"
        );
        assert_eq!(
            got.inversions as i64,
            int(field(case, "inversions")),
            "inversions/{name}: count"
        );
    }
}

#[test]
fn quickselect_fixture() {
    let fixture = load("algorithms/divideandconquer.json");
    let cases = list(&fixture, "quickselect");
    assert!(!cases.is_empty());
    for case in cases {
        let name = text(field(case, "name"));
        let array = ints(field(case, "array"));
        // k = 0 is a valid usize and must be rejected by quickselect itself.
        let k = usize::try_from(int(field(case, "k"))).expect("fixture k >= 0");
        assert_eq!(
            &result(quickselect(&array, k)),
            field(case, "expected"),
            "quickselect/{name}"
        );
    }
}

#[test]
fn closest_pair_fixture() {
    let fixture = load("algorithms/divideandconquer.json");
    let cases = list(&fixture, "closest_pair");
    assert!(!cases.is_empty());
    for case in cases {
        let name = text(field(case, "name"));
        let points: Vec<(i64, i64)> = rows(field(case, "points"))
            .iter()
            .map(|p| (p[0], p[1]))
            .collect();
        let got = closest_pair(&points).map(|d| i64::try_from(d).expect("fits in i64"));
        assert_eq!(&result(got), field(case, "expected"), "closest_pair/{name}");
    }
}

#[test]
fn strassen_fixture() {
    let fixture = load("algorithms/divideandconquer.json");
    let cases = list(&fixture, "strassen");
    assert!(!cases.is_empty());
    for case in cases {
        let name = text(field(case, "name"));
        let (a, b) = (rows(field(case, "a")), rows(field(case, "b")));
        assert_eq!(
            &result(strassen(&a, &b)),
            field(case, "expected"),
            "strassen/{name}"
        );
    }
}
