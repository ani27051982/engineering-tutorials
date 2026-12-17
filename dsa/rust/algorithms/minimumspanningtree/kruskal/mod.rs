//! # Kruskal's minimum spanning tree
//!
//! Sort the edges from cheapest to most expensive and accept each edge
//! that joins two different trees of the forest built so far; skip an edge
//! whose endpoints are already connected (it would close a cycle). A
//! union-find structure answers "already connected?" in nearly O(1).
//! O(E log E) time, O(V) extra space for the union-find.
//!
//! Author: Animesh Kumar Dubey

use crate::algorithms::graphutil::check_vertex;
use crate::algorithms::sorting::mergesort::merge_sort_by_key;
use crate::DsaError;

/// Minimum spanning **forest** of the undirected graph with `n` vertices
/// and signed weighted `edges` `(u, v, w)` (negative weights are fine).
///
/// Returns the accepted edges in acceptance order, each exactly as given
/// (orientation unchanged). A disconnected graph gets one tree per
/// component, so the result has `n − components` edges; self-loops are
/// never accepted.
///
/// 1. **Stable** sort of the edges by weight (the lesson's own
///    [`merge_sort_by_key`]): equal weights keep their input order, which
///    makes the chosen edges deterministic when the MST is not unique.
/// 2. For each edge, accept it iff its endpoints are in different
///    union-find sets, then union the sets.
///
/// Why it works (cut property): the cheapest edge crossing any cut between
/// two trees of the forest belongs to some minimum spanning tree.
///
/// O(E log E) for the sort plus O(E α(V)) for the union-find, O(V + E)
/// extra space.
///
/// # Errors
/// [`DsaError::VertexOutOfRange`] if an edge endpoint is not in `0..n`.
///
/// ```
/// use dsa::algorithms::minimumspanningtree::kruskal::kruskal;
/// let edges = [(0, 1, 2), (0, 3, 6), (1, 2, 3), (1, 3, 8), (1, 4, 5), (2, 4, 7), (3, 4, 9)];
/// let tree = kruskal(5, &edges)?;
/// assert_eq!(tree, vec![(0, 1, 2), (1, 2, 3), (1, 4, 5), (0, 3, 6)]);
/// assert_eq!(tree.iter().map(|e| e.2).sum::<i64>(), 16);
/// # Ok::<(), dsa::DsaError>(())
/// ```
pub fn kruskal(
    n: usize,
    edges: &[(usize, usize, i64)],
) -> Result<Vec<(usize, usize, i64)>, DsaError> {
    for &(u, v, _) in edges {
        check_vertex(u, n)?;
        check_vertex(v, n)?;
    }
    let by_weight = merge_sort_by_key(edges, |edge| edge.2);
    let mut forest = UnionFind::new(n);
    let mut chosen = Vec::with_capacity(n.saturating_sub(1));
    for (u, v, w) in by_weight {
        if forest.union(u, v) {
            chosen.push((u, v, w));
        }
    }
    Ok(chosen)
}

/// Disjoint sets over `0..n` with union by rank and path compression, so
/// any sequence of operations costs O(α(n)) each, amortised (α, the
/// inverse Ackermann function, is below 5 for any practical `n`).
///
/// Kept private and minimal here; the full data-structure lesson is
/// `datastructures/disjointset`.
struct UnionFind {
    /// `parent[x] == x` marks a root (the representative of a set).
    parent: Vec<usize>,
    /// Upper bound on the height of each root's tree.
    rank: Vec<u8>,
}

impl UnionFind {
    /// `n` singleton sets.
    fn new(n: usize) -> Self {
        UnionFind {
            parent: (0..n).collect(),
            rank: vec![0; n],
        }
    }

    /// The root of `x`'s set; points every vertex on the way straight at
    /// the root (path compression). Iterative, so long chains cannot
    /// overflow the stack.
    fn find(&mut self, x: usize) -> usize {
        let mut root = x;
        while self.parent[root] != root {
            root = self.parent[root];
        }
        let mut current = x;
        while self.parent[current] != root {
            let next = self.parent[current];
            self.parent[current] = root;
            current = next;
        }
        root
    }

    /// Merges the sets of `a` and `b`; `false` if they were already one set
    /// (for Kruskal: the edge would close a cycle). The shorter tree goes
    /// under the taller one (union by rank).
    fn union(&mut self, a: usize, b: usize) -> bool {
        let (ra, rb) = (self.find(a), self.find(b));
        if ra == rb {
            return false;
        }
        match self.rank[ra].cmp(&self.rank[rb]) {
            std::cmp::Ordering::Less => self.parent[ra] = rb,
            std::cmp::Ordering::Greater => self.parent[rb] = ra,
            std::cmp::Ordering::Equal => {
                self.parent[rb] = ra;
                self.rank[ra] += 1;
            }
        }
        true
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn ties_keep_input_order() {
        // Bug guarded: an unstable sort may pick (0, 2, 2) before (1, 2, 2).
        let edges = [(2, 3, 1), (0, 1, 1), (1, 2, 2), (0, 2, 2), (0, 3, 5)];
        assert_eq!(
            kruskal(4, &edges),
            Ok(vec![(2, 3, 1), (0, 1, 1), (1, 2, 2)])
        );
    }

    #[test]
    fn disconnected_graph_gives_a_forest() {
        assert_eq!(
            kruskal(5, &[(0, 1, 3), (3, 4, 1)]),
            Ok(vec![(3, 4, 1), (0, 1, 3)])
        );
    }

    #[test]
    fn self_loops_are_never_chosen_and_orientation_is_kept() {
        assert_eq!(
            kruskal(3, &[(0, 0, -5), (0, 1, 2), (1, 2, 2)]),
            Ok(vec![(0, 1, 2), (1, 2, 2)])
        );
        assert_eq!(
            kruskal(2, &[(0, 1, 9), (1, 0, 4), (0, 1, 6)]),
            Ok(vec![(1, 0, 4)])
        );
    }

    #[test]
    fn negative_weights() {
        let edges = [(0, 1, -3), (1, 2, -1), (2, 3, 4), (0, 3, 2), (0, 2, 0)];
        assert_eq!(
            kruskal(4, &edges),
            Ok(vec![(0, 1, -3), (1, 2, -1), (0, 3, 2)])
        );
    }

    #[test]
    fn empty_graphs_and_errors() {
        assert_eq!(kruskal(0, &[]), Ok(vec![]));
        assert_eq!(kruskal(1, &[]), Ok(vec![]));
        assert!(kruskal(2, &[(0, 2, 1)]).is_err());
    }

    #[test]
    fn union_find_basics() {
        let mut sets = UnionFind::new(5);
        assert!(sets.union(0, 1));
        assert!(sets.union(2, 3));
        assert!(!sets.union(1, 0));
        assert!(sets.union(1, 3));
        assert_eq!(sets.find(0), sets.find(2));
        assert_ne!(sets.find(0), sets.find(4));
    }
}
