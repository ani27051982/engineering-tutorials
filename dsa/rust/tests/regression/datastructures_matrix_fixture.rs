//! `datastructures/matrix.json`: one function-style key per operation.
//! Invalid matrices (`[[]]`, ragged rows) fail when they are read, so every
//! operation on them yields `"error"`.
//!
//! Author: Animesh Kumar Dubey

use crate::datastructures_ds_replay::{function_cases, int_rows};
use crate::support::{error, field, int};
use dsa::datastructures::matrix::{Matrix, MatrixError};
use serde_json::{json, Value};

/// Reads field `key` of a case as a matrix (or the error that rejects it).
fn matrix(case: &Value, key: &str) -> Result<Matrix, MatrixError> {
    Matrix::from_rows(&int_rows(field(case, key)))
}

/// Runs every case of `key` through `operation` and compares with
/// `expected`.
fn check(key: &str, operation: impl Fn(&Value) -> Result<Value, MatrixError>) {
    let cases = function_cases("datastructures/matrix.json", key);
    for case in &cases {
        let got = operation(case).unwrap_or_else(|_| error());
        assert_eq!(&got, field(case, "expected"), "{key}: {case}");
    }
}

#[test]
fn matrix_add_fixture() {
    check("add", |c| {
        Ok(matrix(c, "a")?.add(&matrix(c, "b")?)?.to_rows().into())
    });
}

#[test]
fn matrix_multiply_fixture() {
    check("multiply", |c| {
        Ok(matrix(c, "a")?.multiply(&matrix(c, "b")?)?.to_rows().into())
    });
}

#[test]
fn matrix_transpose_fixture() {
    check("transpose", |c| {
        Ok(matrix(c, "a")?.transpose().to_rows().into())
    });
}

#[test]
fn matrix_rotate_clockwise_fixture() {
    check("rotate_clockwise", |c| {
        Ok(matrix(c, "a")?.rotate_clockwise().to_rows().into())
    });
}

#[test]
fn matrix_spiral_order_fixture() {
    check("spiral_order", |c| {
        Ok(matrix(c, "a")?.spiral_order().into())
    });
}

#[test]
fn matrix_search_sorted_fixture() {
    check("search_sorted", |c| {
        let target = int(field(c, "target"));
        let found = matrix(c, "a")?.search_sorted(target);
        Ok(found.map_or(json!([-1, -1]), |(i, j)| json!([i, j])))
    });
}
