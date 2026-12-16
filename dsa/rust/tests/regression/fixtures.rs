//! Loading the shared JSON fixtures and translating their encoding.
//!
//! Fixture encoding (see CONTRIBUTING.md):
//! * `null` = the operation returns nothing (a mutator).
//! * `"error"` = the operation must fail; here that means an `Err`.
//! * `-1` = "not found"; this crate returns `None` instead, so the helpers
//!   below map `None` to `-1` before comparing.

use serde_json::Value;
use std::path::PathBuf;

/// Every fixture file this suite knows how to run. A new JSON file that is
/// not listed here makes `every_fixture_file_is_covered` fail.
pub const KNOWN_FIXTURES: [&str; 10] = [
    "array",
    "binarysearchtree",
    "dynamicprogramming",
    "graph",
    "linkedlist",
    "queue",
    "searching",
    "sorting",
    "stack",
    "twopointers",
];

/// The shared fixture folder: `../fixtures/regression` from the crate root.
/// `CARGO_MANIFEST_DIR` makes it independent of the current directory.
pub fn fixture_dir() -> PathBuf {
    PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("../fixtures/regression")
}

/// Parses `<name>.json` from the fixture folder.
///
/// Panicking is the right failure mode in a test: a missing or malformed
/// fixture should fail loudly with the path in the message.
pub fn load(name: &str) -> Value {
    let path = fixture_dir().join(format!("{name}.json"));
    let text = std::fs::read_to_string(&path)
        .unwrap_or_else(|e| panic!("cannot read {}: {e}", path.display()));
    serde_json::from_str(&text).unwrap_or_else(|e| panic!("bad JSON in {}: {e}", path.display()))
}

/// The value the fixtures use for a failed operation.
pub fn error() -> Value {
    Value::from("error")
}

/// `Ok(v)` becomes `v` as JSON, `Err(_)` becomes `"error"`.
pub fn result<T: Into<Value>, E>(outcome: Result<T, E>) -> Value {
    outcome.map(Into::into).unwrap_or_else(|_| error())
}

/// `Some(i)` becomes `i`, `None` becomes `-1` (the fixtures' "not found").
pub fn index_or_minus_one(found: Option<usize>) -> Value {
    found.map_or(Value::from(-1), Value::from)
}

/// Integer argument `k` of an operation such as `["push", 5]`.
pub fn int_arg(op: &[Value], k: usize) -> i64 {
    op.get(k)
        .and_then(Value::as_i64)
        .unwrap_or_else(|| panic!("operation {op:?} needs integer argument {k}"))
}

/// Index argument `k`. A negative index (the fixtures use `-1`) cannot be a
/// `usize` in Rust, so it is `None`, and the caller reports `"error"`: the
/// type system rejects it before the data structure is even called.
pub fn index_arg(op: &[Value], k: usize) -> Option<usize> {
    usize::try_from(int_arg(op, k)).ok()
}

/// A JSON array of integers as a `Vec<i64>`.
pub fn ints(value: &Value) -> Vec<i64> {
    value
        .as_array()
        .unwrap_or_else(|| panic!("expected an array, got {value}"))
        .iter()
        .map(|x| {
            x.as_i64()
                .unwrap_or_else(|| panic!("expected an integer, got {x}"))
        })
        .collect()
}

/// A JSON array of non-negative integers as a `Vec<usize>`.
pub fn usizes(value: &Value) -> Vec<usize> {
    ints(value)
        .into_iter()
        .map(|x| usize::try_from(x).expect("non-negative integer"))
        .collect()
}

/// Field `key` of a fixture object.
pub fn field<'a>(case: &'a Value, key: &str) -> &'a Value {
    case.get(key)
        .unwrap_or_else(|| panic!("fixture case lacks {key:?}: {case}"))
}

/// The list stored under `key` (for example `"cases"`).
pub fn list<'a>(value: &'a Value, key: &str) -> &'a [Value] {
    field(value, key)
        .as_array()
        .map(Vec::as_slice)
        .unwrap_or_else(|| panic!("{key:?} is not a list"))
}

/// Runs every operation script in `<name>.json`.
///
/// `apply` gets a fresh object per case (built by `new`) and one operation
/// such as `["insert", 2, 7]`, and returns the JSON result. Every mismatch
/// names the case, the step and the operation.
pub fn run_scripts<S>(
    name: &str,
    new: impl Fn() -> S,
    apply: impl Fn(&mut S, &str, &[Value]) -> Value,
) {
    let fixture = load(name);
    let cases = list(&fixture, "cases");
    assert!(!cases.is_empty(), "{name}.json has no cases");
    for case in cases {
        let case_name = field(case, "name").as_str().unwrap_or("?");
        let ops = list(case, "ops");
        let expected = list(case, "expected");
        assert_eq!(
            ops.len(),
            expected.len(),
            "{name}/{case_name}: ops vs expected"
        );
        let mut subject = new();
        for (step, (op, want)) in ops.iter().zip(expected).enumerate() {
            let op = op.as_array().expect("an operation is a list");
            let op_name = op[0].as_str().expect("operation name is a string");
            let got = apply(&mut subject, op_name, op);
            assert_eq!(&got, want, "{name}/{case_name} step {step}: {op:?}");
        }
    }
}

#[test]
fn every_fixture_file_is_covered() {
    let mut on_disk: Vec<String> = std::fs::read_dir(fixture_dir())
        .expect("fixture folder exists")
        .filter_map(|entry| {
            let path = entry.ok()?.path();
            (path.extension()? == "json").then(|| path.file_stem()?.to_str().map(String::from))?
        })
        .collect();
    on_disk.sort();
    assert_eq!(
        on_disk, KNOWN_FIXTURES,
        "a fixture file has no Rust regression test"
    );
}
