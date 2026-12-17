//! `algorithms/twopointers.json`, the key added in phase 2: `three_sum`
//! (sorted list of sorted, distinct value triplets). The older keys are
//! replayed by `algorithms_twopointers_fixture.rs`.
//!
//! Author: Animesh Kumar Dubey

use crate::support::{field, int, ints, list, load, text};
use dsa::algorithms::twopointers::threesum::three_sum;

#[test]
fn three_sum_fixture() {
    let fixture = load("algorithms/twopointers.json");
    let cases = list(&fixture, "three_sum");
    assert!(!cases.is_empty());
    for case in cases {
        let name = text(field(case, "name"));
        let array = ints(field(case, "array"));
        let target = int(field(case, "target"));
        let expected: Vec<Vec<i64>> = list(case, "expected").iter().map(ints).collect();
        let got: Vec<Vec<i64>> = three_sum(&array, target)
            .iter()
            .map(|t| t.to_vec())
            .collect();
        assert_eq!(got, expected, "three_sum/{name}");
    }
}
