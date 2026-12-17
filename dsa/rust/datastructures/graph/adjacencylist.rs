//! # Graph as an adjacency list
//!
//! `adjacency[u]` lists the neighbours of `u` in the order the edges were
//! added; an undirected edge is stored in both endpoints' lists. Space is
//! O(V + E), which is why this is the default representation for large,
//! sparse graphs. `has_edge` and the duplicate check in `add_edge` scan one
//! list, O(degree). [`Graph::neighbors`] returns a sorted copy so that the
//! answer does not depend on insertion order.
//!
//! Author: Animesh Kumar Dubey

use super::{check_new_edge, check_vertex, Graph, GraphError};

/// A simple unweighted graph stored as adjacency lists.
///
/// Invariants: no list contains its own vertex or a duplicate; for an
/// undirected graph `v` is in `adjacency[u]` exactly when `u` is in
/// `adjacency[v]`; `edges` counts each edge once.
///
/// ```
/// use dsa::datastructures::graph::adjacencylist::AdjacencyListGraph;
/// use dsa::datastructures::graph::Graph;
///
/// let mut g = AdjacencyListGraph::new(3, true);
/// g.add_edge(0, 2).unwrap();
/// g.add_edge(0, 1).unwrap();
/// assert_eq!(g.neighbors(0), Ok(vec![1, 2]));
/// assert_eq!(g.in_degree(2), Ok(1));
/// assert!(g.add_edge(1, 1).is_err()); // no self-loops
/// ```
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct AdjacencyListGraph {
    adjacency: Vec<Vec<usize>>,
    directed: bool,
    edges: usize,
}

impl AdjacencyListGraph {
    /// A graph with vertices `0..n` and no edges. O(n).
    pub fn new(n: usize, directed: bool) -> Self {
        Self {
            adjacency: vec![Vec::new(); n],
            directed,
            edges: 0,
        }
    }
}

impl Graph for AdjacencyListGraph {
    fn vertex_count(&self) -> usize {
        self.adjacency.len()
    }

    fn edge_count(&self) -> usize {
        self.edges
    }

    fn is_directed(&self) -> bool {
        self.directed
    }

    /// O(deg(u)) for the duplicate check.
    fn add_edge(&mut self, u: usize, v: usize) -> Result<bool, GraphError> {
        check_new_edge(u, v, self.vertex_count())?;
        if self.adjacency[u].contains(&v) {
            return Ok(false);
        }
        self.adjacency[u].push(v);
        if !self.directed {
            self.adjacency[v].push(u);
        }
        self.edges += 1;
        Ok(true)
    }

    /// O(deg(u) + deg(v)). For an undirected graph both copies of the edge
    /// go, or `has_edge(v, u)` would still be `true`.
    fn remove_edge(&mut self, u: usize, v: usize) -> Result<bool, GraphError> {
        check_vertex(u, self.vertex_count())?;
        check_vertex(v, self.vertex_count())?;
        let Some(position) = self.adjacency[u].iter().position(|&w| w == v) else {
            return Ok(false);
        };
        self.adjacency[u].remove(position);
        if !self.directed {
            self.adjacency[v].retain(|&w| w != u);
        }
        self.edges -= 1;
        Ok(true)
    }

    /// O(deg(u)).
    fn has_edge(&self, u: usize, v: usize) -> Result<bool, GraphError> {
        check_vertex(u, self.vertex_count())?;
        check_vertex(v, self.vertex_count())?;
        Ok(self.adjacency[u].contains(&v))
    }

    /// O(deg log deg): a sorted copy of the list.
    fn neighbors(&self, u: usize) -> Result<Vec<usize>, GraphError> {
        check_vertex(u, self.vertex_count())?;
        let mut out = self.adjacency[u].clone();
        out.sort_unstable();
        Ok(out)
    }

    /// O(deg(u)): the list length, no sorting needed.
    fn degree(&self, u: usize) -> Result<usize, GraphError> {
        check_vertex(u, self.vertex_count())?;
        Ok(self.adjacency[u].len())
    }

    /// O(V + E): count `u` in every list (each list has it at most once).
    fn in_degree(&self, u: usize) -> Result<usize, GraphError> {
        check_vertex(u, self.vertex_count())?;
        Ok(self
            .adjacency
            .iter()
            .filter(|list| list.contains(&u))
            .count())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn empty_graph() {
        let g = AdjacencyListGraph::new(0, false);
        assert_eq!((g.vertex_count(), g.edge_count()), (0, 0));
        assert!(g.edges().is_empty());
        assert!(g.neighbors(0).is_err());
    }

    #[test]
    fn undirected_edges_listed_once_and_removed_both_ways() {
        let mut g = AdjacencyListGraph::new(4, false);
        assert_eq!(g.add_edge(0, 3), Ok(true));
        assert_eq!(g.add_edge(3, 0), Ok(false));
        assert_eq!(g.add_edge(2, 1), Ok(true));
        assert_eq!(g.edges(), vec![(0, 3), (1, 2)]);
        assert_eq!(g.edge_count(), 2);
        assert_eq!(g.remove_edge(3, 0), Ok(true));
        assert_eq!(g.has_edge(0, 3), Ok(false));
        assert_eq!(g.neighbors(0), Ok(vec![]));
        assert_eq!(g.remove_edge(0, 3), Ok(false));
    }

    #[test]
    fn directed_degrees() {
        let mut g = AdjacencyListGraph::new(3, true);
        g.add_edge(0, 1).unwrap();
        g.add_edge(2, 1).unwrap();
        g.add_edge(1, 0).unwrap();
        assert_eq!(g.degree(1), Ok(1));
        assert_eq!(g.in_degree(1), Ok(2));
        assert_eq!(g.edges(), vec![(0, 1), (1, 0), (2, 1)]);
    }

    #[test]
    fn rejects_bad_vertices_and_self_loops_without_changes() {
        let mut g = AdjacencyListGraph::new(2, false);
        assert_eq!(g.add_edge(1, 1), Err(GraphError::SelfLoop { vertex: 1 }));
        assert_eq!(
            g.add_edge(0, 2),
            Err(GraphError::VertexOutOfRange {
                vertex: 2,
                vertex_count: 2
            })
        );
        assert!(g.has_edge(5, 0).is_err() && g.degree(9).is_err() && g.in_degree(2).is_err());
        assert_eq!(g.edge_count(), 0);
    }
}
