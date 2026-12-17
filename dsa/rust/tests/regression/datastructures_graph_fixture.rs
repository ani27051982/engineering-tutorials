//! `datastructures/graph.json`: every case runs against BOTH the adjacency
//! list and the adjacency matrix, through the shared `Graph` trait. A
//! negative vertex cannot be a `usize`, so the conversion reports
//! `"error"`.
//!
//! Author: Animesh Kumar Dubey

use crate::datastructures_ds_replay::run_keyed_scripts;
use crate::support::{boolean, error, index_arg, result, uint};
use dsa::datastructures::graph::adjacencylist::AdjacencyListGraph;
use dsa::datastructures::graph::adjacencymatrix::AdjacencyMatrixGraph;
use dsa::datastructures::graph::Graph;
use serde_json::{json, Value};

/// One script step against any representation.
fn apply(g: &mut dyn Graph, op: &str, args: &[Value]) -> Value {
    let vertex = |k| index_arg(args, k);
    match op {
        "vertex_count" => g.vertex_count().into(),
        "edge_count" => g.edge_count().into(),
        "edges" => g
            .edges()
            .into_iter()
            .map(|(u, v)| json!([u, v]))
            .collect::<Vec<_>>()
            .into(),
        "neighbors" => vertex(1).map_or_else(error, |u| result(g.neighbors(u))),
        "degree" => vertex(1).map_or_else(error, |u| result(g.degree(u))),
        "in_degree" => vertex(1).map_or_else(error, |u| result(g.in_degree(u))),
        "add_edge" | "remove_edge" | "has_edge" => match (vertex(1), vertex(2)) {
            (Some(u), Some(v)) => result(match op {
                "add_edge" => g.add_edge(u, v),
                "remove_edge" => g.remove_edge(u, v),
                _ => g.has_edge(u, v),
            }),
            _ => error(),
        },
        other => panic!("unknown graph operation {other}"),
    }
}

#[test]
fn adjacency_list_graph_fixture() {
    let cases = run_keyed_scripts(
        "datastructures/graph.json",
        "cases",
        |args| AdjacencyListGraph::new(uint(&args[0]), boolean(&args[1])),
        |g, op, args| apply(g, op, args),
    );
    assert_eq!(cases, 6);
}

#[test]
fn adjacency_matrix_graph_fixture() {
    let cases = run_keyed_scripts(
        "datastructures/graph.json",
        "cases",
        |args| AdjacencyMatrixGraph::new(uint(&args[0]), boolean(&args[1])),
        |g, op, args| apply(g, op, args),
    );
    assert_eq!(cases, 6);
}
