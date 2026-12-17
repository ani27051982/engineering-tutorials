//! `algorithms/searching.json`: `binary_search` (leftmost, `-1` when
//! absent) and `lower_bound` on every case.
//!
//! Author: Animesh Kumar Dubey

use crate::support::{field, index_or_minus_one, int, ints, list, load, text};
use dsa::algorithms::searching::binarysearch::{binary_search, lower_bound};

#[test]
fn binary_search_fixture() {
    let fixture = load("algorithms/searching.json");
    for case in list(&fixture, "cases") {
        let name = text(field(case, "name"));
        let array = ints(field(case, "array"));
        let target = int(field(case, "target"));
        assert_eq!(
            index_or_minus_one(binary_search(&array, &target)),
            *field(case, "binary_search"),
            "binary_search/{name}"
        );
    }
}

#[test]
fn lower_bound_fixture() {
    let fixture = load("algorithms/searching.json");
    for case in list(&fixture, "cases") {
        let name = text(field(case, "name"));
        let array = ints(field(case, "array"));
        let target = int(field(case, "target"));
        assert_eq!(
            lower_bound(&array, &target) as i64,
            int(field(case, "lower_bound")),
            "lower_bound/{name}"
        );
    }
}
