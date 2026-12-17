//! `algorithms/graphtraversal.json`: BFS and DFS orders (`traversal`),
//! `has_cycle` (`cycle_detection`), `connected_components` and the
//! bipartite check (`bipartite`: `expected` vs `is_bipartite`, `coloring`
//! vs `bipartite_coloring`, where `None` is the fixture's `[]`). Graphs
//! are plain `n` + `edges`, exactly as the functions take them; `Err` (or
//! an input a Rust type cannot hold) is `"error"`.
//!
//! Author: Animesh Kumar Dubey

use crate::core_regression_helpers::{directed, groups, name, or_error, source, vertex_count};
use crate::support::{field, list, load, weighted_edges};
use dsa::algorithms::graphtraversal::bfs::bfs;
use dsa::algorithms::graphtraversal::bipartitecheck::{bipartite_coloring, is_bipartite};
use dsa::algorithms::graphtraversal::connectedcomponents::connected_components;
use dsa::algorithms::graphtraversal::cycledetection::has_cycle;
use dsa::algorithms::graphtraversal::dfs::dfs;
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
fn traversal_fixture() {
    let fixture = load("algorithms/graphtraversal.json");
    for case in list(&fixture, "traversal") {
        let inputs = graph(case).zip(source(case));
        let d = directed(case);
        let got_bfs = or_error(inputs.clone(), |((n, edges), s)| {
            bfs(n, &edges, d, s).map(Value::from)
        });
        let got_dfs = or_error(inputs, |((n, edges), s)| {
            dfs(n, &edges, d, s).map(Value::from)
        });
        assert_eq!(got_bfs, *field(case, "bfs"), "bfs/{}", name(case));
        assert_eq!(got_dfs, *field(case, "dfs"), "dfs/{}", name(case));
    }
}

#[test]
fn cycle_detection_fixture() {
    let fixture = load("algorithms/graphtraversal.json");
    for case in list(&fixture, "cycle_detection") {
        let d = directed(case);
        let got = or_error(graph(case), |(n, edges)| {
            has_cycle(n, &edges, d).map(Value::from)
        });
        assert_eq!(got, *field(case, "expected"), "has_cycle/{}", name(case));
    }
}

#[test]
fn connected_components_fixture() {
    let fixture = load("algorithms/graphtraversal.json");
    for case in list(&fixture, "connected_components") {
        let got = or_error(graph(case), |(n, edges)| {
            connected_components(n, &edges).map(groups)
        });
        assert_eq!(
            got,
            *field(case, "expected"),
            "connected_components/{}",
            name(case)
        );
    }
}

#[test]
fn bipartite_fixture() {
    let fixture = load("algorithms/graphtraversal.json");
    for case in list(&fixture, "bipartite") {
        let got = or_error(graph(case), |(n, edges)| {
            is_bipartite(n, &edges).map(Value::from)
        });
        assert_eq!(got, *field(case, "expected"), "is_bipartite/{}", name(case));
        let got = or_error(graph(case), |(n, edges)| {
            bipartite_coloring(n, &edges).map(|c| Value::from(c.unwrap_or_default()))
        });
        assert_eq!(
            got,
            *field(case, "coloring"),
            "bipartite_coloring/{}",
            name(case)
        );
    }
}
