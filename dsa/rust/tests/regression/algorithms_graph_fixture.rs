//! `algorithms/graph.json`: BFS and DFS orders (`traversal`), Dijkstra
//! distances (`shortest_path`, `-1` = unreachable) and Kahn's topological
//! order (`topological`, `[]` on a cycle). Graphs are given as plain
//! `n` + `edges` (+ `directed`, `source`), exactly as the functions take them.

use crate::support::{boolean, field, ints, list, load, text, uint, usizes, weighted_edges};
use dsa::algorithms::graphordering::topologicalsortkahn::topological_sort_kahn;
use dsa::algorithms::graphtraversal::bfs::bfs;
use dsa::algorithms::graphtraversal::dfs::dfs;
use dsa::algorithms::shortestpath::dijkstra::dijkstra;
use serde_json::Value;

/// `n`, `directed` (default `true`) and `source` (default 0) of a case.
fn shape(case: &Value) -> (usize, bool, usize) {
    let n = uint(field(case, "n"));
    let directed = case.get("directed").is_none_or(boolean);
    let source = case.get("source").map_or(0, uint);
    (n, directed, source)
}

#[test]
fn bfs_and_dfs_fixture() {
    let fixture = load("algorithms/graph.json");
    for case in list(&fixture, "traversal") {
        let name = text(field(case, "name"));
        let (n, directed, source) = shape(case);
        let edges = weighted_edges(case);
        assert_eq!(
            bfs(n, &edges, directed, source).unwrap(),
            usizes(field(case, "bfs")),
            "bfs/{name}"
        );
        assert_eq!(
            dfs(n, &edges, directed, source).unwrap(),
            usizes(field(case, "dfs")),
            "dfs/{name}"
        );
    }
}

#[test]
fn dijkstra_fixture() {
    let fixture = load("algorithms/graph.json");
    for case in list(&fixture, "shortest_path") {
        let name = text(field(case, "name"));
        let (n, directed, source) = shape(case);
        // None (unreachable) is -1 in the fixture.
        let got: Vec<i64> = dijkstra(n, &weighted_edges(case), directed, source)
            .unwrap()
            .into_iter()
            .map(|d| d.map_or(-1, |d| d as i64))
            .collect();
        assert_eq!(got, ints(field(case, "distances")), "dijkstra/{name}");
    }
}

#[test]
fn topological_sort_kahn_fixture() {
    let fixture = load("algorithms/graph.json");
    for case in list(&fixture, "topological") {
        let name = text(field(case, "name"));
        let (n, _, _) = shape(case);
        assert_eq!(
            topological_sort_kahn(n, &weighted_edges(case)).unwrap(),
            usizes(field(case, "order")),
            "topological/{name}"
        );
    }
}
