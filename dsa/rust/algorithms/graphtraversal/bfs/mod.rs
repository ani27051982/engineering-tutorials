//! # Breadth-first search (BFS)
//!
//! Explore the graph level by level from a source: first the source, then
//! every vertex one edge away, then two edges away, and so on. The frontier
//! is a FIFO queue, here the tutorial [`Queue`] from `datastructures/queue`.
//! O(V + E) time, O(V) space.
//!
//! Author: Animesh Kumar Dubey

use crate::algorithms::graphutil::{adjacency, check_vertex, Edge};
use crate::datastructures::queue::Queue;
use crate::DsaError;

/// Breadth-first search from `source` over `n` vertices and `edges`.
///
/// Returns the vertices in the order they are dequeued, which is
/// non-decreasing distance in edges; ties follow adjacency order (edge input
/// order). Only vertices reachable from `source` appear. O(V + E).
///
/// Vertices are marked as seen when they are **enqueued**, not when they
/// are dequeued; marking late lets a vertex enter the queue twice.
///
/// # Errors
/// [`DsaError::VertexOutOfRange`] if `source` or an edge endpoint is not in
/// `0..n`.
///
/// ```
/// use dsa::algorithms::graphtraversal::bfs::bfs;
/// let edges = [(0, 1), (0, 2), (1, 3), (1, 4), (2, 5)];
/// assert_eq!(bfs(6, &edges, false, 0)?, vec![0, 1, 2, 3, 4, 5]);
/// # Ok::<(), dsa::DsaError>(())
/// ```
pub fn bfs<E: Edge>(
    n: usize,
    edges: &[E],
    directed: bool,
    source: usize,
) -> Result<Vec<usize>, DsaError> {
    check_vertex(source, n)?;
    let neighbours = adjacency(n, edges, directed)?;
    let mut seen = vec![false; n];
    let mut order = Vec::new();
    let mut queue = Queue::new();
    seen[source] = true;
    queue.enqueue(source);
    // `dequeue` is `Err(Empty)` once the frontier is exhausted.
    while let Ok(u) = queue.dequeue() {
        order.push(u);
        for &v in &neighbours[u] {
            if !seen[v] {
                seen[v] = true;
                queue.enqueue(v);
            }
        }
    }
    Ok(order)
}

#[cfg(test)]
mod tests {
    use super::*;

    const TREE: [(usize, usize); 5] = [(0, 1), (0, 2), (1, 3), (1, 4), (2, 5)];

    #[test]
    fn visits_level_by_level() {
        assert_eq!(bfs(6, &TREE, false, 0), Ok(vec![0, 1, 2, 3, 4, 5]));
        assert_eq!(bfs(6, &TREE, false, 3), Ok(vec![3, 1, 0, 4, 2, 5]));
    }

    #[test]
    fn directed_traversal_skips_unreachable_vertices() {
        assert_eq!(bfs(4, &[(1, 0), (0, 2)], true, 0), Ok(vec![0, 2]));
        assert_eq!(bfs::<(usize, usize)>(3, &[], true, 1), Ok(vec![1]));
    }

    #[test]
    fn accepts_weighted_edges_and_ignores_weights() {
        assert_eq!(bfs(3, &[(0, 2, 9), (0, 1, 1)], true, 0), Ok(vec![0, 2, 1]));
    }

    #[test]
    fn invalid_vertices_are_errors() {
        assert_eq!(
            bfs(2, &[(0, 1)], true, 2),
            Err(DsaError::VertexOutOfRange {
                vertex: 2,
                vertex_count: 2
            })
        );
        assert!(bfs(2, &[(0, 7)], true, 0).is_err());
    }
}
