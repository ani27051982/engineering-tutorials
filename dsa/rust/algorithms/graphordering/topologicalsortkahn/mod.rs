//! # Topological sort (Kahn's algorithm)
//!
//! Order the vertices of a directed graph so that every edge `u -> v` has
//! `u` before `v`. Kahn's algorithm repeatedly outputs a vertex with no
//! remaining incoming edges and removes its outgoing edges. O(V + E).
//!
//! Author: Animesh Kumar Dubey

use crate::algorithms::graphutil::{adjacency, Edge};
use crate::datastructures::queue::Queue;
use crate::DsaError;

/// Kahn's topological sort of the **directed** graph with `n` vertices and
/// `edges` (weights, if any, are ignored).
///
/// The FIFO queue (the tutorial [`Queue`]) is seeded with every zero
/// in-degree vertex in ascending id order, and each vertex's out-edges are
/// processed in input order, which makes the result deterministic and equal
/// across languages.
///
/// Returns an empty `Vec` if the graph has a cycle: some vertex never
/// reaches in-degree 0, so no order exists. O(V + E).
///
/// # Errors
/// [`DsaError::VertexOutOfRange`] if an edge endpoint is not in `0..n`.
///
/// ```
/// use dsa::algorithms::graphordering::topologicalsortkahn::topological_sort_kahn;
/// let prerequisites = [(5, 2), (5, 0), (4, 0), (4, 1), (2, 3), (3, 1)];
/// assert_eq!(topological_sort_kahn(6, &prerequisites)?, vec![4, 5, 2, 0, 3, 1]);
/// assert!(topological_sort_kahn(2, &[(0, 1), (1, 0)])?.is_empty());
/// # Ok::<(), dsa::DsaError>(())
/// ```
pub fn topological_sort_kahn<E: Edge>(n: usize, edges: &[E]) -> Result<Vec<usize>, DsaError> {
    let successors = adjacency(n, edges, true)?;
    let mut in_degree = vec![0usize; n];
    for list in &successors {
        for &v in list {
            in_degree[v] += 1;
        }
    }
    let mut queue = Queue::new();
    for (vertex, _) in in_degree.iter().enumerate().filter(|(_, &d)| d == 0) {
        queue.enqueue(vertex);
    }
    let mut order = Vec::with_capacity(n);
    while let Ok(u) = queue.dequeue() {
        order.push(u);
        for &v in &successors[u] {
            // Removing u's edge to v; v is free once nothing points at it.
            in_degree[v] -= 1;
            if in_degree[v] == 0 {
                queue.enqueue(v);
            }
        }
    }
    // Vertices on (or behind) a cycle never reach in-degree 0.
    Ok(if order.len() == n { order } else { Vec::new() })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn respects_every_edge() {
        let edges = [(5, 2), (5, 0), (4, 0), (4, 1), (2, 3), (3, 1)];
        let order = topological_sort_kahn(6, &edges).unwrap();
        assert_eq!(order, vec![4, 5, 2, 0, 3, 1]);
        let position = |x: usize| order.iter().position(|&y| y == x).unwrap();
        for (u, v) in edges {
            assert!(position(u) < position(v));
        }
    }

    #[test]
    fn a_cycle_gives_an_empty_order() {
        let cycle = [(0, 1), (1, 2), (2, 0)];
        assert_eq!(topological_sort_kahn(3, &cycle), Ok(vec![]));
        // A self-loop is a cycle too.
        assert_eq!(topological_sort_kahn(2, &[(1, 1)]), Ok(vec![]));
    }

    #[test]
    fn no_edges_gives_ascending_ids() {
        assert_eq!(
            topological_sort_kahn::<(usize, usize)>(3, &[]),
            Ok(vec![0, 1, 2])
        );
        assert_eq!(topological_sort_kahn::<(usize, usize)>(0, &[]), Ok(vec![]));
    }

    #[test]
    fn invalid_vertices_are_errors() {
        assert!(topological_sort_kahn(2, &[(0, 2)]).is_err());
    }
}
