//! # Dijkstra's shortest paths
//!
//! Grow a set of vertices whose shortest distance is final, always settling
//! next the unsettled vertex with the smallest tentative distance (taken
//! from a min-heap). O((V + E) log V) time with a binary heap.
//!
//! Author: Animesh Kumar Dubey

use crate::algorithms::graphutil::{check_vertex, weighted_adjacency, Edge};
use crate::DsaError;
use std::cmp::Reverse;
use std::collections::BinaryHeap;

/// Shortest distances from `source` over `n` vertices and weighted `edges`.
///
/// `result[v]` is the smallest total weight of a path `source -> v`, or
/// `None` if `v` is unreachable (the fixtures write that as `-1`).
/// Unweighted `(u, v)` edges count as weight 1. O((V + E) log V).
///
/// Correct only because weights are non-negative (`u64`): once a vertex is
/// popped with the smallest tentative distance, no later path can be
/// shorter. Distances saturate at `u64::MAX` instead of overflowing.
///
/// # Errors
/// [`DsaError::VertexOutOfRange`] if `source` or an edge endpoint is not in
/// `0..n`.
///
/// ```
/// use dsa::algorithms::shortestpath::dijkstra::dijkstra;
/// let edges = [(0, 1, 4), (0, 2, 1), (2, 1, 2)];
/// assert_eq!(dijkstra(4, &edges, true, 0)?, vec![Some(0), Some(3), Some(1), None]);
/// # Ok::<(), dsa::DsaError>(())
/// ```
pub fn dijkstra<E: Edge>(
    n: usize,
    edges: &[E],
    directed: bool,
    source: usize,
) -> Result<Vec<Option<u64>>, DsaError> {
    check_vertex(source, n)?;
    let adjacency = weighted_adjacency(n, edges, directed)?;
    let mut distance: Vec<Option<u64>> = vec![None; n];
    // BinaryHeap is a max-heap; Reverse turns it into a min-heap.
    let mut heap = BinaryHeap::new();
    distance[source] = Some(0);
    heap.push(Reverse((0u64, source)));
    while let Some(Reverse((dist_u, u))) = heap.pop() {
        // "Lazy deletion": skip stale entries instead of decreasing keys.
        if distance[u].is_some_and(|best| dist_u > best) {
            continue;
        }
        for &(v, weight) in &adjacency[u] {
            let candidate = dist_u.saturating_add(weight);
            if distance[v].is_none_or(|best| candidate < best) {
                distance[v] = Some(candidate);
                heap.push(Reverse((candidate, v)));
            }
        }
    }
    Ok(distance)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn prefers_cheaper_longer_paths() {
        let edges = [
            (0, 1, 4),
            (0, 2, 1),
            (2, 1, 2),
            (1, 3, 1),
            (2, 3, 5),
            (3, 4, 3),
        ];
        assert_eq!(
            dijkstra(5, &edges, true, 0),
            Ok(vec![Some(0), Some(3), Some(1), Some(4), Some(7)])
        );
    }

    #[test]
    fn reports_unreachable_as_none() {
        assert_eq!(
            dijkstra(3, &[(0, 1, 7)], false, 0),
            Ok(vec![Some(0), Some(7), None])
        );
    }

    #[test]
    fn undirected_edges_work_both_ways() {
        assert_eq!(
            dijkstra(3, &[(0, 1, 2), (1, 2, 3)], false, 2),
            Ok(vec![Some(5), Some(3), Some(0)])
        );
    }

    #[test]
    fn unweighted_edges_count_as_one() {
        assert_eq!(
            dijkstra(3, &[(0, 1), (1, 2)], true, 0),
            Ok(vec![Some(0), Some(1), Some(2)])
        );
    }

    #[test]
    fn invalid_vertices_are_errors() {
        assert!(dijkstra(3, &[(0, 1, 1)], true, 3).is_err());
        assert!(dijkstra(3, &[(0, 4, 1)], true, 0).is_err());
    }
}
