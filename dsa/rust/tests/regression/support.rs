//! Shared helpers for the regression suite: loading the JSON fixtures,
//! translating their encoding, replaying operation scripts, and a guard that
//! every fixture file has a test file. Test files use these helpers; adding
//! a test should never require editing this file.
//!
//! Fixture encoding (see CONTRIBUTING.md):
//! * `null` = the operation returns nothing (a mutator); see [`done`].
//! * `"error"` = the operation must fail; here that means an `Err`.
//! * `-1` = "not found"; this crate returns `None` instead, so the helpers
//!   below map `None` to `-1` before comparing.
//!
//! Author: Animesh Kumar Dubey

use serde_json::Value;
use std::path::{Path, PathBuf};

/// The shared fixture folder: `../fixtures/regression` from the crate root.
/// `CARGO_MANIFEST_DIR` makes it independent of the current directory.
pub fn fixture_dir() -> PathBuf {
    PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("../fixtures/regression")
}

/// Parses a fixture file given by its path relative to the fixture folder,
/// for example `load("algorithms/sorting.json")` or
/// `load("datastructures/stack.json")`.
///
/// Panicking is the right failure mode in a test: a missing or malformed
/// fixture should fail loudly with the path in the message.
pub fn load(relative_path: &str) -> Value {
    let path = fixture_dir().join(relative_path);
    let text = std::fs::read_to_string(&path)
        .unwrap_or_else(|e| panic!("cannot read {}: {e}", path.display()));
    serde_json::from_str(&text).unwrap_or_else(|e| panic!("bad JSON in {}: {e}", path.display()))
}

/// The value the fixtures use for a failed operation.
pub fn error() -> Value {
    Value::from("error")
}

/// The value the fixtures use for an operation that returns nothing.
pub fn done() -> Value {
    Value::Null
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

/// A JSON integer as `i64`.
pub fn int(value: &Value) -> i64 {
    value
        .as_i64()
        .unwrap_or_else(|| panic!("expected an integer, got {value}"))
}

/// A JSON non-negative integer as `usize` (a count, an index, a vertex id).
pub fn uint(value: &Value) -> usize {
    usize::try_from(int(value))
        .unwrap_or_else(|_| panic!("expected a non-negative integer, got {value}"))
}

/// A JSON string as `&str`.
pub fn text(value: &Value) -> &str {
    value
        .as_str()
        .unwrap_or_else(|| panic!("expected a string, got {value}"))
}

/// A JSON boolean as `bool`.
pub fn boolean(value: &Value) -> bool {
    value
        .as_bool()
        .unwrap_or_else(|| panic!("expected a bool, got {value}"))
}

/// A JSON array of integers as a `Vec<i64>`.
pub fn ints(value: &Value) -> Vec<i64> {
    value
        .as_array()
        .unwrap_or_else(|| panic!("expected an array, got {value}"))
        .iter()
        .map(int)
        .collect()
}

/// A JSON array of non-negative integers as a `Vec<usize>`.
pub fn usizes(value: &Value) -> Vec<usize> {
    value
        .as_array()
        .unwrap_or_else(|| panic!("expected an array, got {value}"))
        .iter()
        .map(uint)
        .collect()
}

/// A JSON array of non-negative integers as a `Vec<u64>`.
pub fn u64s(value: &Value) -> Vec<u64> {
    ints(value)
        .into_iter()
        .map(|x| u64::try_from(x).expect("non-negative integer"))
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

/// Graph edges from a fixture: each `[u, v]` becomes `(u, v, 1)` and each
/// `[u, v, w]` becomes `(u, v, w)`, ready for any graph algorithm.
pub fn weighted_edges(case: &Value) -> Vec<(usize, usize, u64)> {
    list(case, "edges")
        .iter()
        .map(|edge| {
            let edge = usizes(edge);
            let weight = edge.get(2).map_or(1, |&w| w as u64);
            (edge[0], edge[1], weight)
        })
        .collect()
}

/// Runs every operation script in a data-structure fixture, given by its
/// path relative to the fixture folder (`"datastructures/stack.json"`).
///
/// `apply` gets a fresh object per case (built by `new`) and one operation
/// such as `["insert", 2, 7]`, and returns the JSON result. Every mismatch
/// names the file, the case, the step and the operation.
pub fn run_scripts<S>(
    relative_path: &str,
    new: impl Fn() -> S,
    apply: impl Fn(&mut S, &str, &[Value]) -> Value,
) {
    let fixture = load(relative_path);
    let cases = list(&fixture, "cases");
    assert!(!cases.is_empty(), "{relative_path} has no cases");
    for case in cases {
        let case_name = field(case, "name").as_str().unwrap_or("?");
        let ops = list(case, "ops");
        let expected = list(case, "expected");
        assert_eq!(
            ops.len(),
            expected.len(),
            "{relative_path}/{case_name}: ops vs expected"
        );
        let mut subject = new();
        for (step, (op, want)) in ops.iter().zip(expected).enumerate() {
            let op = op.as_array().expect("an operation is a list");
            let op_name = op[0].as_str().expect("operation name is a string");
            let got = apply(&mut subject, op_name, op);
            assert_eq!(
                &got, want,
                "{relative_path}/{case_name} step {step}: {op:?}"
            );
        }
    }
}

/// A sort as the sorting fixture sees it: integers in, sorted integers out.
pub type Sorter = fn(&[i64]) -> Vec<i64>;

/// Runs every case of `algorithms/sorting.json` against each
/// `(name, sort)` in `sorters`, and checks that no sort mutates its input.
/// Each sorting fixture file passes its own table, so adding a sort never
/// means editing another sort's test file.
pub fn check_sorting_fixture(sorters: &[(&str, Sorter)]) {
    let fixture = load("algorithms/sorting.json");
    let cases = list(&fixture, "cases");
    assert!(!cases.is_empty(), "algorithms/sorting.json has no cases");
    for case in cases {
        let name = text(field(case, "name"));
        let input = ints(field(case, "input"));
        let expected = ints(field(case, "expected"));
        for (sort_name, sort) in sorters {
            let snapshot = input.clone();
            assert_eq!(sort(&input), expected, "{sort_name}/{name}");
            assert_eq!(input, snapshot, "{sort_name}/{name}: mutated its input");
        }
    }
}

/// Runs `job` on a thread with a deliberately small stack (256 KiB), so
/// that unbounded recursion fails in a test instead of passing by luck on a
/// big stack.
pub fn with_small_stack(job: impl FnOnce() + Send + 'static) {
    std::thread::Builder::new()
        .stack_size(256 * 1024)
        .spawn(job)
        .expect("spawn test thread")
        .join()
        .expect("job panicked or overflowed its stack");
}

/// Every `*.json` under `dir`, as paths relative to `root` with `/`.
fn json_files(root: &Path, dir: &Path, found: &mut Vec<String>) {
    for entry in std::fs::read_dir(dir).expect("fixture folder exists") {
        let path = entry.expect("readable entry").path();
        if path.is_dir() {
            json_files(root, &path, found);
        } else if path.extension().is_some_and(|ext| ext == "json") {
            let relative = path.strip_prefix(root).expect("inside root");
            let parts: Vec<&str> = relative.iter().map(|p| p.to_str().unwrap()).collect();
            found.push(parts.join("/"));
        }
    }
}

/// Guard: every fixture file `<area>/<name>.json` must have a test file
/// `tests/regression/<area>_<name>_fixture.rs` or
/// `tests/regression/<area>_<name>_<anything>_fixture.rs`. A fixture that
/// nobody reads would otherwise pass silently.
#[test]
fn every_fixture_file_has_a_test_file() {
    let root = fixture_dir();
    let mut fixtures = Vec::new();
    json_files(&root, &root, &mut fixtures);
    assert!(!fixtures.is_empty(), "no fixtures under {}", root.display());

    let test_dir = PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("tests/regression");
    let test_files: Vec<String> = std::fs::read_dir(&test_dir)
        .expect("regression folder exists")
        .filter_map(|entry| {
            let path = entry.ok()?.path();
            Some(path.file_stem()?.to_str()?.to_owned())
        })
        .collect();

    let uncovered: Vec<&String> = fixtures
        .iter()
        .filter(|fixture| {
            let prefix = fixture.trim_end_matches(".json").replace('/', "_");
            !test_files.iter().any(|stem| {
                stem == &format!("{prefix}_fixture")
                    || (stem.starts_with(&format!("{prefix}_")) && stem.ends_with("_fixture"))
            })
        })
        .collect();
    assert!(
        uncovered.is_empty(),
        "fixture files without a Rust regression test file: {uncovered:?}"
    );
}
