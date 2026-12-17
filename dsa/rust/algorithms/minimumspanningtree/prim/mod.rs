//! # Prim's minimum spanning tree
//!
//! Grow one tree from a start vertex: repeatedly add the cheapest edge
//! that leaves the tree. A min-heap of candidate edges finds that edge
//! quickly; "lazy" Prim leaves outdated candidates in the heap and skips
//! them when popped. O(E log E) time, O(V + E) space.
//!
//! Author: Animesh Kumar Dubey

use crate::algorithms::graphutil::check_vertex;
use crate::DsaError;
use std::cmp::Reverse;
use std::collections::BinaryHeap;

/// Minimum spanning **forest** of the undirected graph with `n` vertices
/// and signed weighted `edges` `(u, v, w)` (negative weights are fine).
///
/// Each returned edge is `(u, v, w)` with `u` already in the tree when the
/// edge was added. The tree grows from vertex 0; whenever the heap runs
/// empty (the current component is finished), growth restarts from the
/// smallest vertex not yet in the forest, so a disconnected graph gets one
/// tree per component.
///
/// 1. Put the start vertex in the tree and push its edges `(w, u, v)`.
/// 2. Pop the cheapest. If `v` is already in the tree the entry is stale
///    (an edge inside the tree, a self-loop, or a dearer parallel edge):
///    skip it. Otherwise add the edge and push `v`'s edges to outside
///    vertices.
///
/// Why it works (cut property): the cheapest edge between the tree and the
/// rest of the graph belongs to some minimum spanning tree.
///
/// Heap ties are broken by `(w, u, v)`; when several MSTs exist, Prim may
/// pick a different (equally light) one than Kruskal.
///
/// O(E log E) time (each edge is pushed at most twice), O(V + E) space.
///
/// # Errors
/// [`DsaError::VertexOutOfRange`] if an edge endpoint is not in `0..n`.
///
/// ```
/// use dsa::algorithms::minimumspanningtree::prim::prim;
/// let edges = [(0, 1, 2), (0, 3, 6), (1, 2, 3), (1, 3, 8), (1, 4, 5), (2, 4, 7), (3, 4, 9)];
/// let tree = prim(5, &edges)?;
/// assert_eq!(tree, vec![(0, 1, 2), (1, 2, 3), (1, 4, 5), (0, 3, 6)]);
/// # Ok::<(), dsa::DsaError>(())
/// ```
pub fn prim(n: usize, edges: &[(usize, usize, i64)]) -> Result<Vec<(usize, usize, i64)>, DsaError> {
    let mut incident: Vec<Vec<(usize, i64)>> = vec![Vec::new(); n];
    for &(u, v, w) in edges {
        check_vertex(u, n)?;
        check_vertex(v, n)?;
        incident[u].push((v, w));
        incident[v].push((u, w));
    }
    let mut in_tree = vec![false; n];
    let mut chosen = Vec::with_capacity(n.saturating_sub(1));
    // Min-heap of candidate edges (weight, from inside, to outside).
    let mut heap: BinaryHeap<Reverse<(i64, usize, usize)>> = BinaryHeap::new();
    for root in 0..n {
        if in_tree[root] {
            continue; // already part of an earlier tree
        }
        add_vertex(root, &incident, &mut in_tree, &mut heap);
        while let Some(Reverse((w, u, v))) = heap.pop() {
            if in_tree[v] {
                continue; // stale entry: both ends are already in the tree
            }
            chosen.push((u, v, w));
            add_vertex(v, &incident, &mut in_tree, &mut heap);
        }
    }
    Ok(chosen)
}

/// Puts `u` in the tree and pushes its edges that leave the tree.
fn add_vertex(
    u: usize,
    incident: &[Vec<(usize, i64)>],
    in_tree: &mut [bool],
    heap: &mut BinaryHeap<Reverse<(i64, usize, usize)>>,
) {
    in_tree[u] = true;
    for &(v, w) in &incident[u] {
        if !in_tree[v] {
            heap.push(Reverse((w, u, v)));
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn total(edges: &[(usize, usize, i64)]) -> i64 {
        edges.iter().map(|e| e.2).sum()
    }

    #[test]
    fn every_edge_starts_inside_the_tree() {
        let edges = [
            (0, 1, 10),
            (1, 2, 10),
            (2, 3, 1),
            (3, 4, 1),
            (4, 5, 1),
            (0, 5, 2),
            (1, 4, 3),
        ];
        let tree = prim(6, &edges).unwrap();
        assert_eq!(total(&tree), 8);
        assert_eq!(tree.len(), 5);
        let mut inside = [false; 6];
        inside[0] = true;
        for &(u, v, _) in &tree {
            assert!(inside[u] && !inside[v], "{u} -> {v}");
            inside[v] = true;
        }
    }

    #[test]
    fn disconnected_graph_gives_a_forest() {
        // Bug guarded: stopping when the component of vertex 0 is done.
        assert_eq!(
            prim(5, &[(0, 1, 3), (3, 4, 1)]),
            Ok(vec![(0, 1, 3), (3, 4, 1)])
        );
    }

    #[test]
    fn stale_entries_and_self_loops_are_skipped() {
        assert_eq!(
            prim(2, &[(0, 1, 9), (1, 0, 4), (0, 1, 6)]),
            Ok(vec![(0, 1, 4)])
        );
        assert_eq!(
            prim(3, &[(0, 0, -5), (0, 1, 2), (1, 2, 2)]),
            Ok(vec![(0, 1, 2), (1, 2, 2)])
        );
    }

    #[test]
    fn negative_weights() {
        let edges = [(0, 1, -3), (1, 2, -1), (2, 3, 4), (0, 3, 2), (0, 2, 0)];
        assert_eq!(total(&prim(4, &edges).unwrap()), -2);
    }

    #[test]
    fn empty_graphs_and_errors() {
        assert_eq!(prim(0, &[]), Ok(vec![]));
        assert_eq!(prim(3, &[]), Ok(vec![]));
        assert!(prim(2, &[(0, 2, 1)]).is_err());
    }
}
