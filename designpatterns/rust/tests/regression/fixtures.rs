//! Loading the shared JSON fixtures and small helpers for reading them.
//!
//! Author: Animesh Kumar Dubey

use std::fs;
use std::path::PathBuf;

use serde_json::Value;

/// Reads `../fixtures/regression/<name>.json`, relative to this language
/// folder (`CARGO_MANIFEST_DIR`), so the tests work from any working directory.
pub fn load(name: &str) -> Value {
    let path: PathBuf = [
        env!("CARGO_MANIFEST_DIR"),
        "..",
        "fixtures",
        "regression",
        &format!("{name}.json"),
    ]
    .iter()
    .collect();
    let text =
        fs::read_to_string(&path).unwrap_or_else(|e| panic!("cannot read {}: {e}", path.display()));
    serde_json::from_str(&text)
        .unwrap_or_else(|e| panic!("invalid JSON in {}: {e}", path.display()))
}

/// The `cases` array of a fixture file.
pub fn cases(fixture: &Value) -> &Vec<Value> {
    fixture["cases"]
        .as_array()
        .expect("fixture has a cases array")
}

/// A string field, panicking with the field name if it is missing.
pub fn str_of<'a>(value: &'a Value, field: &str) -> &'a str {
    value[field]
        .as_str()
        .unwrap_or_else(|| panic!("missing string field {field}"))
}

/// An unsigned integer field.
pub fn u64_of(value: &Value, field: &str) -> u64 {
    value[field]
        .as_u64()
        .unwrap_or_else(|| panic!("missing integer field {field}"))
}

/// The case's `name`, for assertion messages.
pub fn name(case: &Value) -> &str {
    case["name"].as_str().unwrap_or("<unnamed>")
}
