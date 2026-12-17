//! Named regressions for the graph data structure (both representations).
//!
//! Author: Animesh Kumar Dubey

use dsa::datastructures::graph::adjacencylist::AdjacencyListGraph;
use dsa::datastructures::graph::adjacencymatrix::AdjacencyMatrixGraph;
use dsa::datastructures::graph::{Graph, GraphError};

fn both_undirected(n: usize) -> [Box<dyn Graph>; 2] {
    [
        Box::new(AdjacencyListGraph::new(n, false)),
        Box::new(AdjacencyMatrixGraph::new(n, false)),
    ]
}

#[test]
fn undirected_remove_edge_removes_both_directions() {
    // Bug: removing only u -> v leaves has_edge(v, u) true.
    for mut g in both_undirected(3) {
        g.add_edge(0, 2).unwrap();
        assert_eq!(g.remove_edge(2, 0), Ok(true));
        assert_eq!(g.has_edge(0, 2), Ok(false));
        assert_eq!(g.has_edge(2, 0), Ok(false));
        assert_eq!(g.edge_count(), 0);
    }
}

#[test]
fn graph_rejects_parallel_edges_and_self_loops() {
    // Bug: the list happily stores duplicates and loops that the matrix
    // cannot represent, so the two disagree.
    for mut g in both_undirected(3) {
        assert_eq!(g.add_edge(1, 1), Err(GraphError::SelfLoop { vertex: 1 }));
        assert_eq!(g.add_edge(0, 1), Ok(true));
        assert_eq!(g.add_edge(0, 1), Ok(false));
        assert_eq!(g.add_edge(1, 0), Ok(false));
        assert_eq!(g.edge_count(), 1);
        assert_eq!(g.degree(0), Ok(1));
    }
}

#[test]
fn undirected_edges_listed_once() {
    // Bug: listing both (u, v) and (v, u) doubles every undirected edge.
    for mut g in both_undirected(4) {
        g.add_edge(3, 0).unwrap();
        g.add_edge(1, 2).unwrap();
        assert_eq!(g.edges(), vec![(0, 3), (1, 2)]);
    }
}
