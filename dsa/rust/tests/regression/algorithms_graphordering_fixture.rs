//! `algorithms/graphordering.json`: both topological sorts (`topological`:
//! `kahn` and `dfs`, `[]` on a cycle) and both SCC algorithms
//! (`strongly_connected_components`, normalised). `Err` is `"error"`.
//!
//! Author: Animesh Kumar Dubey

use crate::core_regression_helpers::{groups, name, or_error, vertex_count};
use crate::support::{field, list, load, weighted_edges};
use dsa::algorithms::graphordering::kosaraju::kosaraju;
use dsa::algorithms::graphordering::tarjan::tarjan;
use dsa::algorithms::graphordering::topologicalsortdfs::topological_sort_dfs;
use dsa::algorithms::graphordering::topologicalsortkahn::topological_sort_kahn;
use serde_json::Value;

/// `n` and the edge list of a case.
type Graph = (usize, Vec<(usize, usize, u64)>);

/// Parsed `(n, edges)` of a case, `None` if `n` is negative. Weights are
/// ignored by every function here, so the shared `weighted_edges` reader
/// is enough.
fn graph(case: &Value) -> Option<Graph> {
    Some((vertex_count(case)?, weighted_edges(case)))
}

#[test]
fn topological_fixture() {
    let fixture = load("algorithms/graphordering.json");
    for case in list(&fixture, "topological") {
        let kahn = or_error(graph(case), |(n, edges)| {
            topological_sort_kahn(n, &edges).map(Value::from)
        });
        assert_eq!(kahn, *field(case, "kahn"), "kahn/{}", name(case));
        let dfs = or_error(graph(case), |(n, edges)| {
            topological_sort_dfs(n, &edges).map(Value::from)
        });
        assert_eq!(dfs, *field(case, "dfs"), "dfs/{}", name(case));
    }
}

#[test]
fn strongly_connected_components_fixture() {
    let fixture = load("algorithms/graphordering.json");
    for case in list(&fixture, "strongly_connected_components") {
        let expected = field(case, "expected");
        let by_kosaraju = or_error(graph(case), |(n, edges)| kosaraju(n, &edges).map(groups));
        assert_eq!(by_kosaraju, *expected, "kosaraju/{}", name(case));
        let by_tarjan = or_error(graph(case), |(n, edges)| tarjan(n, &edges).map(groups));
        assert_eq!(by_tarjan, *expected, "tarjan/{}", name(case));
    }
}
