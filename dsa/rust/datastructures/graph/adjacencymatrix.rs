//! # Graph as an adjacency matrix
//!
//! An `n × n` table where cell `(u, v)` says whether the edge `u → v`
//! exists; an undirected edge sets both `(u, v)` and `(v, u)`. Any single
//! edge is read or written in O(1), at the price of O(V²) space and O(V) to
//! list a vertex's neighbours (the whole row is scanned). The table is one
//! flat `Vec<bool>` indexed `u * n + v`: one allocation, rows contiguous.
//!
//! A matrix cannot hold a parallel edge (a cell is just true or false) and
//! its diagonal would make a self-loop ambiguous, which is why the shared
//! [`Graph`] interface forbids both.
//!
//! Author: Animesh Kumar Dubey

use super::{check_new_edge, check_vertex, Graph, GraphError};

/// A simple unweighted graph stored as an adjacency matrix.
///
/// Invariants: the diagonal is all `false`; for an undirected graph the
/// matrix is symmetric; `edges` counts each edge once.
///
/// ```
/// use dsa::datastructures::graph::adjacencymatrix::AdjacencyMatrixGraph;
/// use dsa::datastructures::graph::Graph;
///
/// let mut g = AdjacencyMatrixGraph::new(3, false);
/// g.add_edge(2, 0).unwrap();
/// assert_eq!(g.has_edge(0, 2), Ok(true));
/// assert_eq!(g.edges(), vec![(0, 2)]);
/// ```
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct AdjacencyMatrixGraph {
    cells: Vec<bool>,
    n: usize,
    directed: bool,
    edges: usize,
}

impl AdjacencyMatrixGraph {
    /// A graph with vertices `0..n` and no edges. O(n²) time and space.
    pub fn new(n: usize, directed: bool) -> Self {
        Self {
            cells: vec![false; n * n],
            n,
            directed,
            edges: 0,
        }
    }

    fn cell(&self, u: usize, v: usize) -> bool {
        self.cells[u * self.n + v]
    }

    fn set(&mut self, u: usize, v: usize, present: bool) {
        self.cells[u * self.n + v] = present;
        if !self.directed {
            self.cells[v * self.n + u] = present;
        }
    }
}

impl Graph for AdjacencyMatrixGraph {
    fn vertex_count(&self) -> usize {
        self.n
    }

    fn edge_count(&self) -> usize {
        self.edges
    }

    fn is_directed(&self) -> bool {
        self.directed
    }

    /// O(1).
    fn add_edge(&mut self, u: usize, v: usize) -> Result<bool, GraphError> {
        check_new_edge(u, v, self.n)?;
        if self.cell(u, v) {
            return Ok(false);
        }
        self.set(u, v, true);
        self.edges += 1;
        Ok(true)
    }

    /// O(1).
    fn remove_edge(&mut self, u: usize, v: usize) -> Result<bool, GraphError> {
        check_vertex(u, self.n)?;
        check_vertex(v, self.n)?;
        if !self.cell(u, v) {
            return Ok(false);
        }
        self.set(u, v, false);
        self.edges -= 1;
        Ok(true)
    }

    /// O(1).
    fn has_edge(&self, u: usize, v: usize) -> Result<bool, GraphError> {
        check_vertex(u, self.n)?;
        check_vertex(v, self.n)?;
        Ok(self.cell(u, v))
    }

    /// O(V): scan row `u`; already ascending.
    fn neighbors(&self, u: usize) -> Result<Vec<usize>, GraphError> {
        check_vertex(u, self.n)?;
        Ok((0..self.n).filter(|&v| self.cell(u, v)).collect())
    }

    /// O(V): scan column `u`.
    fn in_degree(&self, u: usize) -> Result<usize, GraphError> {
        check_vertex(u, self.n)?;
        Ok((0..self.n).filter(|&v| self.cell(v, u)).count())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn symmetric_when_undirected() {
        let mut g = AdjacencyMatrixGraph::new(3, false);
        g.add_edge(0, 1).unwrap();
        assert_eq!((g.has_edge(1, 0), g.in_degree(0)), (Ok(true), Ok(1)));
        assert_eq!(g.remove_edge(1, 0), Ok(true));
        assert_eq!(g.has_edge(0, 1), Ok(false));
        assert_eq!(g.edge_count(), 0);
    }

    #[test]
    fn directed_is_one_way() {
        let mut g = AdjacencyMatrixGraph::new(3, true);
        assert_eq!(g.add_edge(0, 1), Ok(true));
        assert_eq!(g.add_edge(1, 0), Ok(true));
        assert_eq!(g.add_edge(0, 1), Ok(false));
        assert_eq!(g.has_edge(2, 0), Ok(false));
        assert_eq!(g.edges(), vec![(0, 1), (1, 0)]);
        assert_eq!(g.degree(0), Ok(1));
    }

    #[test]
    fn rejects_self_loops_and_bad_vertices() {
        let mut g = AdjacencyMatrixGraph::new(2, true);
        assert_eq!(g.add_edge(0, 0), Err(GraphError::SelfLoop { vertex: 0 }));
        assert!(g.add_edge(0, 7).is_err());
        assert!(g.remove_edge(7, 0).is_err());
        assert!(g.neighbors(2).is_err());
        assert_eq!(g.edge_count(), 0);
    }
}
