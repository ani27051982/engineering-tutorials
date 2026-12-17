//! # Graph utilities (support code, not a lesson)
//!
//! Every graph algorithm in this crate takes **plain inputs**:
//!
//! * `n`: the number of vertices, numbered `0..n`;
//! * `edges`: a slice of `(u, v)` (weight 1) or `(u, v, weight)` tuples;
//! * `directed`: whether `(u, v)` also means `(v, u)`, where it matters;
//! * a `source` vertex, where it matters.
//!
//! The helpers here turn those inputs into **adjacency lists** with the
//! two rules every language in this repository follows, because they decide
//! which neighbour a traversal visits first and the shared fixtures depend
//! on them:
//!
//! 1. `adjacency[u]` keeps edges **in input order** (never sorted or
//!    de-duplicated).
//! 2. An undirected edge `(u, v)` is appended to `u`'s list and to `v`'s
//!    list at the moment it is read.
//!
//! The graph *data structure* lesson (adjacency list vs adjacency matrix)
//! lives in `datastructures/graph`; this module is only plumbing for the
//! algorithm lessons.
//!
//! Author: Animesh Kumar Dubey

use crate::DsaError;

/// An edge as the algorithms accept it: anything that can name its two
/// endpoints and a non-negative weight.
///
/// Implemented for `(u, v)` (weight 1) and `(u, v, weight)`, so callers can
/// write `bfs(3, &[(0, 1), (1, 2)], false, 0)` or pass weighted edges to the
/// same function. Weights are `u64`, so a negative weight cannot even be
/// expressed (Dijkstra relies on that).
pub trait Edge {
    /// The `(from, to)` vertex ids.
    fn endpoints(&self) -> (usize, usize);
    /// The edge weight; 1 for unweighted edges.
    fn weight(&self) -> u64;
}

impl Edge for (usize, usize) {
    fn endpoints(&self) -> (usize, usize) {
        *self
    }

    fn weight(&self) -> u64 {
        1
    }
}

impl Edge for (usize, usize, u64) {
    fn endpoints(&self) -> (usize, usize) {
        (self.0, self.1)
    }

    fn weight(&self) -> u64 {
        self.2
    }
}

/// Adjacency lists with weights: `list[u]` holds `(v, weight)` for every
/// edge leaving `u`, in input order.
pub type WeightedAdjacency = Vec<Vec<(usize, u64)>>;

/// Adjacency lists without weights: `list[u]` holds every `v` with an edge
/// `u -> v`, in input order.
pub type Adjacency = Vec<Vec<usize>>;

/// `Ok(())` if `vertex` is one of `0..vertex_count`. O(1).
///
/// # Errors
/// [`DsaError::VertexOutOfRange`] otherwise.
///
/// ```
/// use dsa::algorithms::graphutil::check_vertex;
/// assert!(check_vertex(2, 3).is_ok());
/// assert!(check_vertex(3, 3).is_err());
/// ```
pub fn check_vertex(vertex: usize, vertex_count: usize) -> Result<(), DsaError> {
    if vertex < vertex_count {
        Ok(())
    } else {
        Err(DsaError::VertexOutOfRange {
            vertex,
            vertex_count,
        })
    }
}

/// Builds weighted adjacency lists for `n` vertices. O(V + E).
///
/// # Errors
/// [`DsaError::VertexOutOfRange`] if any edge names a vertex outside `0..n`.
///
/// ```
/// use dsa::algorithms::graphutil::weighted_adjacency;
/// let adjacency = weighted_adjacency(3, &[(0, 1, 5), (1, 2, 7)], false)?;
/// assert_eq!(adjacency[1], vec![(0, 5), (2, 7)]);
/// # Ok::<(), dsa::DsaError>(())
/// ```
pub fn weighted_adjacency<E: Edge>(
    n: usize,
    edges: &[E],
    directed: bool,
) -> Result<WeightedAdjacency, DsaError> {
    let mut adjacency = vec![Vec::new(); n];
    for edge in edges {
        let (u, v) = edge.endpoints();
        check_vertex(u, n)?;
        check_vertex(v, n)?;
        adjacency[u].push((v, edge.weight()));
        if !directed {
            // Appended now, not after all edges: that keeps the order
            // identical to the other languages.
            adjacency[v].push((u, edge.weight()));
        }
    }
    Ok(adjacency)
}

/// Builds unweighted adjacency lists for `n` vertices (weights, if any,
/// are ignored). O(V + E).
///
/// # Errors
/// [`DsaError::VertexOutOfRange`] if any edge names a vertex outside `0..n`.
///
/// ```
/// use dsa::algorithms::graphutil::adjacency;
/// assert_eq!(adjacency(3, &[(0, 1), (0, 2)], true)?, vec![vec![1, 2], vec![], vec![]]);
/// # Ok::<(), dsa::DsaError>(())
/// ```
pub fn adjacency<E: Edge>(n: usize, edges: &[E], directed: bool) -> Result<Adjacency, DsaError> {
    Ok(weighted_adjacency(n, edges, directed)?
        .into_iter()
        .map(|list| list.into_iter().map(|(v, _)| v).collect())
        .collect())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn undirected_edges_appear_in_both_lists_in_input_order() {
        let edges = [(0, 1), (0, 2), (1, 3), (1, 4), (2, 5)];
        let lists = weighted_adjacency(6, &edges, false).unwrap();
        assert_eq!(lists[1], vec![(0, 1), (3, 1), (4, 1)]);
        assert_eq!(lists[0], vec![(1, 1), (2, 1)]);
    }

    #[test]
    fn directed_edges_appear_once() {
        let lists = adjacency(3, &[(0, 1, 9), (2, 0, 4)], true).unwrap();
        assert_eq!(lists, vec![vec![1], vec![], vec![0]]);
    }

    #[test]
    fn parallel_edges_and_self_loops_are_kept() {
        let lists = adjacency(2, &[(0, 1), (0, 1), (1, 1)], true).unwrap();
        assert_eq!(lists, vec![vec![1, 1], vec![1]]);
    }

    #[test]
    fn out_of_range_vertices_are_errors() {
        assert_eq!(
            adjacency(2, &[(0, 5)], true),
            Err(DsaError::VertexOutOfRange {
                vertex: 5,
                vertex_count: 2
            })
        );
        assert!(weighted_adjacency(0, &[(0, 0, 1)], false).is_err());
        assert_eq!(
            weighted_adjacency::<(usize, usize)>(0, &[], false),
            Ok(vec![])
        );
    }
}
