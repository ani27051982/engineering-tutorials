//! # Depth-first search (DFS)
//!
//! Go as deep as possible along one path before backing up: visit a vertex,
//! then recursively each unvisited neighbour in adjacency order (recursive
//! pre-order). O(V + E) time, O(V) space for the visited marks and the
//! recursion.
//!
//! Author: Animesh Kumar Dubey

use crate::algorithms::graphutil::{adjacency, check_vertex, Adjacency, Edge};
use crate::DsaError;

/// Depth-first search from `source` over `n` vertices and `edges`:
/// recursive pre-order, trying neighbours in adjacency (edge input) order.
/// Only reachable vertices appear. O(V + E).
///
/// The recursion is as deep as the longest DFS path (up to V), which is
/// fine for teaching-sized graphs; an explicit stack avoids that limit but
/// must push neighbours in reverse to produce the same order.
///
/// # Errors
/// [`DsaError::VertexOutOfRange`] if `source` or an edge endpoint is not in
/// `0..n`.
///
/// ```
/// use dsa::algorithms::graphtraversal::dfs::dfs;
/// let edges = [(0, 1), (0, 2), (1, 3), (1, 4), (2, 5)];
/// assert_eq!(dfs(6, &edges, false, 0)?, vec![0, 1, 3, 4, 2, 5]);
/// # Ok::<(), dsa::DsaError>(())
/// ```
pub fn dfs<E: Edge>(
    n: usize,
    edges: &[E],
    directed: bool,
    source: usize,
) -> Result<Vec<usize>, DsaError> {
    check_vertex(source, n)?;
    let neighbours = adjacency(n, edges, directed)?;
    let mut seen = vec![false; n];
    let mut order = Vec::new();
    visit(&neighbours, source, &mut seen, &mut order);
    Ok(order)
}

/// Marks `u`, records it, then recurses into each unseen neighbour.
fn visit(neighbours: &Adjacency, u: usize, seen: &mut [bool], order: &mut Vec<usize>) {
    seen[u] = true;
    order.push(u);
    for &v in &neighbours[u] {
        // Re-check here, not before the loop: an earlier sibling's subtree
        // may have reached `v` already.
        if !seen[v] {
            visit(neighbours, v, seen, order);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const TREE: [(usize, usize); 5] = [(0, 1), (0, 2), (1, 3), (1, 4), (2, 5)];

    #[test]
    fn goes_deep_first() {
        assert_eq!(dfs(6, &TREE, false, 0), Ok(vec![0, 1, 3, 4, 2, 5]));
    }

    #[test]
    fn revisits_nothing_on_a_cycle() {
        let cycle = [(0, 1), (1, 2), (2, 0), (0, 2)];
        assert_eq!(dfs(3, &cycle, true, 0), Ok(vec![0, 1, 2]));
    }

    #[test]
    fn directed_traversal_skips_unreachable_vertices() {
        assert_eq!(dfs(4, &[(1, 0), (0, 2)], true, 0), Ok(vec![0, 2]));
    }

    #[test]
    fn invalid_vertices_are_errors() {
        assert!(dfs(2, &[(0, 1)], true, 9).is_err());
        assert!(dfs(2, &[(3, 1)], true, 0).is_err());
    }
}
