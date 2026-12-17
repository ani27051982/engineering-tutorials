//! `algorithms/dynamicprogramming.json`, the keys added in phase 2: `lis`
//! (length and canonical sequence), `edit_distance` and `matrix_chain`
//! (cost and parenthesisation, `"error"` for invalid dimensions). The
//! older keys are replayed by `algorithms_dynamicprogramming_fixture.rs`.
//!
//! Author: Animesh Kumar Dubey

use crate::support::{error, field, int, ints, list, load, text};
use dsa::algorithms::dynamicprogramming::editdistance::edit_distance;
use dsa::algorithms::dynamicprogramming::longestincreasingsubsequence::{lis_length, lis_sequence};
use dsa::algorithms::dynamicprogramming::matrixchainmultiplication::matrix_chain;
use serde_json::Value;

#[test]
fn lis_fixture() {
    let fixture = load("algorithms/dynamicprogramming.json");
    let cases = list(&fixture, "lis");
    assert!(!cases.is_empty());
    for case in cases {
        let name = text(field(case, "name"));
        let array = ints(field(case, "array"));
        assert_eq!(
            lis_length(&array) as i64,
            int(field(case, "length")),
            "lis_length/{name}"
        );
        assert_eq!(
            lis_sequence(&array),
            ints(field(case, "sequence")),
            "lis_sequence/{name}"
        );
    }
}

#[test]
fn edit_distance_fixture() {
    let fixture = load("algorithms/dynamicprogramming.json");
    let cases = list(&fixture, "edit_distance");
    assert!(!cases.is_empty());
    for case in cases {
        let (a, b) = (text(field(case, "a")), text(field(case, "b")));
        assert_eq!(
            edit_distance(a, b) as i64,
            int(field(case, "expected")),
            "edit_distance({a:?}, {b:?})"
        );
    }
}

#[test]
fn matrix_chain_fixture() {
    let fixture = load("algorithms/dynamicprogramming.json");
    let cases = list(&fixture, "matrix_chain");
    assert!(!cases.is_empty());
    for case in cases {
        let name = text(field(case, "name"));
        let dims = ints(field(case, "dims"));
        let (cost, order) = match matrix_chain(&dims) {
            Ok(best) => (Value::from(best.cost), Value::from(best.parenthesization)),
            Err(_) => (error(), error()),
        };
        assert_eq!(&cost, field(case, "cost"), "matrix_chain/{name}: cost");
        assert_eq!(
            &order,
            field(case, "parenthesization"),
            "matrix_chain/{name}: parenthesization"
        );
    }
}
