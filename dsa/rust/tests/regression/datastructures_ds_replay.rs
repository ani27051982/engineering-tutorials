//! Helpers for the data-structure fixtures added in the expansion (keys
//! other than `"cases"`, constructor `args`, function-style cases). They
//! live in their own file so the shared `support.rs` stays untouched; the
//! JSON encoding is the one described there (`null` = returns nothing,
//! `"error"` = must fail).
//!
//! Author: Animesh Kumar Dubey

use crate::support::{field, list, load};
use serde_json::Value;

/// Replays every operation script under `key` of the fixture file at
/// `relative_path`, building a fresh object per case with `new(args)`
/// (`args` is `[]` when the case has none), and returns how many cases ran.
/// Every mismatch names the file, key, case, step and operation.
pub fn run_keyed_scripts<S>(
    relative_path: &str,
    key: &str,
    new: impl Fn(&[Value]) -> S,
    apply: impl Fn(&mut S, &str, &[Value]) -> Value,
) -> usize {
    let fixture = load(relative_path);
    let cases = list(&fixture, key);
    assert!(!cases.is_empty(), "{relative_path}/{key} has no cases");
    for case in cases {
        let case_name = field(case, "name").as_str().unwrap_or("?");
        let args = case
            .get("args")
            .and_then(Value::as_array)
            .map(Vec::as_slice)
            .unwrap_or_default();
        let ops = list(case, "ops");
        let expected = list(case, "expected");
        assert_eq!(
            ops.len(),
            expected.len(),
            "{key}/{case_name}: ops vs expected"
        );
        let mut subject = new(args);
        for (step, (op, want)) in ops.iter().zip(expected).enumerate() {
            let op = op.as_array().expect("an operation is a list");
            let op_name = op[0].as_str().expect("operation name is a string");
            let got = apply(&mut subject, op_name, op);
            assert_eq!(
                &got, want,
                "{relative_path}/{key}/{case_name} step {step}: {op:?}"
            );
        }
    }
    cases.len()
}

/// The function-style cases under `key` (each has its input fields plus
/// `expected`).
pub fn function_cases(relative_path: &str, key: &str) -> Vec<Value> {
    let fixture = load(relative_path);
    let cases = list(&fixture, key).to_vec();
    assert!(!cases.is_empty(), "{relative_path}/{key} has no cases");
    cases
}

/// String argument `k` of an operation such as `["insert", 0, "abc"]`.
pub fn str_arg(op: &[Value], k: usize) -> &str {
    op.get(k)
        .and_then(Value::as_str)
        .unwrap_or_else(|| panic!("operation {op:?} needs string argument {k}"))
}

/// `Some(v)` becomes `v` as JSON, `None` becomes `"error"`: for lookups
/// that return `Option` in Rust but must fail in the fixtures.
pub fn some_or_error<T: Into<Value>>(found: Option<T>) -> Value {
    found.map_or_else(crate::support::error, Into::into)
}

/// A list of rows of integers (a matrix, or a list of groups).
pub fn int_rows(value: &Value) -> Vec<Vec<i64>> {
    value
        .as_array()
        .unwrap_or_else(|| panic!("expected a list of rows, got {value}"))
        .iter()
        .map(crate::support::ints)
        .collect()
}
