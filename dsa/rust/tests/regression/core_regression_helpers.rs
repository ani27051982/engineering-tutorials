//! Helpers for the CORE algorithm fixture files (sorting, searching and the
//! graph categories). Kept in their own module so `support.rs` stays
//! untouched; use them as `crate::core_regression_helpers::...`.
//!
//! Author: Animesh Kumar Dubey

use crate::support::{boolean, error, field, int, list, text};
use serde_json::Value;

/// `n` of a graph case, or `None` when the fixture's `n` is negative (a
/// `usize` cannot hold it, so the case must report `"error"`).
pub fn vertex_count(case: &Value) -> Option<usize> {
    usize::try_from(int(field(case, "n"))).ok()
}

/// The `directed` flag of a case (graph files without it are directed).
pub fn directed(case: &Value) -> bool {
    case.get("directed").is_none_or(boolean)
}

/// The `source` of a case, or `None` when it is negative.
pub fn source(case: &Value) -> Option<usize> {
    usize::try_from(int(field(case, "source"))).ok()
}

/// One edge `[u, v]` or `[u, v, w]` as signed integers (`w` defaults to 1).
fn raw_edge(edge: &Value) -> (i64, i64, i64) {
    let parts = edge.as_array().expect("an edge is a list");
    let w = parts.get(2).map_or(1, int);
    (int(&parts[0]), int(&parts[1]), w)
}

/// Edges with signed weights, for Bellman-Ford, Floyd-Warshall, Kruskal
/// and Prim. `None` if an endpoint is negative (not representable as a
/// vertex id, so the case must report `"error"`).
pub fn signed_edges(case: &Value) -> Option<Vec<(usize, usize, i64)>> {
    list(case, "edges")
        .iter()
        .map(|edge| {
            let (u, v, w) = raw_edge(edge);
            Some((usize::try_from(u).ok()?, usize::try_from(v).ok()?, w))
        })
        .collect()
}

/// Edges with `u64` weights, for the lessons built on `graphutil::Edge`.
/// `None` if an endpoint or a weight is negative: Dijkstra's weights are
/// unsigned, so "negative weight is an error" is rejected by the type
/// before the algorithm runs (like a negative index elsewhere).
pub fn unsigned_edges(case: &Value) -> Option<Vec<(usize, usize, u64)>> {
    list(case, "edges")
        .iter()
        .map(|edge| {
            let (u, v, w) = raw_edge(edge);
            Some((
                usize::try_from(u).ok()?,
                usize::try_from(v).ok()?,
                u64::try_from(w).ok()?,
            ))
        })
        .collect()
}

/// The case name, for failure messages.
pub fn name(case: &Value) -> &str {
    text(field(case, "name"))
}

/// `Some(x)` as `x`, `None` as JSON `null`.
pub fn nullable(value: Option<i64>) -> Value {
    value.map_or(Value::Null, Value::from)
}

/// A list of vertex lists (components) as JSON.
pub fn groups(components: Vec<Vec<usize>>) -> Value {
    Value::from(components)
}

/// `[r, c]` as a cell, or `None` if a coordinate is negative.
pub fn cell(value: &Value) -> Option<(usize, usize)> {
    let parts = value.as_array().expect("a cell is [row, col]");
    Some((
        usize::try_from(int(&parts[0])).ok()?,
        usize::try_from(int(&parts[1])).ok()?,
    ))
}

/// Runs `compute` on a case's parsed inputs; `None` inputs (unrepresentable
/// values) and `Err` results both become `"error"`.
pub fn or_error<T, E>(inputs: Option<T>, compute: impl FnOnce(T) -> Result<Value, E>) -> Value {
    inputs.map_or_else(error, |inputs| compute(inputs).unwrap_or_else(|_| error()))
}
