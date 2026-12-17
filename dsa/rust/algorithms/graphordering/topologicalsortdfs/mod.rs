//! # Topological sort (DFS finishing order)
//!
//! In a DFS of a directed acyclic graph, a vertex finishes only after
//! everything reachable from it has finished. So listing vertices by
//! *decreasing* finishing time puts every `u` before every `v` it points
//! to: that is a topological order. A neighbour that is still on the DFS
//! path (GREY) means a cycle, and then no order exists. O(V + E).
//!
//! Author: Animesh Kumar Dubey

use crate::algorithms::graphutil::{adjacency, Edge};
use crate::DsaError;

/// Topological order of the **directed** graph with `n` vertices and
/// `edges` (weights ignored), from the reversed DFS finishing order; an
/// empty `Vec` if the graph has a cycle (a self-loop included).
///
/// DFS is started from vertices `0, 1, ..., n − 1` in ascending order
/// (skipping finished ones) and tries neighbours in adjacency order; a
/// vertex is appended to `post` when it **finishes**, and the answer is
/// `post` reversed. With no edges and `n = 3` that gives `[2, 1, 0]`:
/// different from Kahn's `[0, 1, 2]`, and just as valid.
///
/// Cycle check: a three-colour DFS. Only an edge to a GREY vertex (still
/// on the current path) closes a cycle; a plain "visited" flag would also
/// fire on edges to finished vertices, which are fine.
///
/// The DFS uses an explicit stack of (vertex, next neighbour) frames, so a
/// long chain cannot overflow the call stack. O(V + E) time, O(V) extra
/// space.
///
/// # Errors
/// [`DsaError::VertexOutOfRange`] if an edge endpoint is not in `0..n`.
///
/// ```
/// use dsa::algorithms::graphordering::topologicalsortdfs::topological_sort_dfs;
/// let prerequisites = [(5, 2), (5, 0), (4, 0), (4, 1), (2, 3), (3, 1)];
/// assert_eq!(topological_sort_dfs(6, &prerequisites)?, vec![5, 4, 2, 3, 1, 0]);
/// assert!(topological_sort_dfs(2, &[(0, 1), (1, 0)])?.is_empty());
/// # Ok::<(), dsa::DsaError>(())
/// ```
pub fn topological_sort_dfs<E: Edge>(n: usize, edges: &[E]) -> Result<Vec<usize>, DsaError> {
    #[derive(Clone, Copy, PartialEq, Eq)]
    enum Colour {
        White,
        Grey,
        Black,
    }
    let successors = adjacency(n, edges, true)?;
    let mut colour = vec![Colour::White; n];
    let mut post = Vec::with_capacity(n);
    for start in 0..n {
        if colour[start] != Colour::White {
            continue;
        }
        colour[start] = Colour::Grey;
        let mut stack = vec![(start, 0usize)];
        while let Some(top) = stack.last_mut() {
            let (u, next) = *top;
            if let Some(&v) = successors[u].get(next) {
                top.1 += 1;
                match colour[v] {
                    Colour::Grey => return Ok(Vec::new()), // back edge: cycle
                    Colour::White => {
                        colour[v] = Colour::Grey;
                        stack.push((v, 0));
                    }
                    Colour::Black => {} // already placed after u: fine
                }
            } else {
                // Every successor of u is finished, so u can finish too.
                colour[u] = Colour::Black;
                post.push(u);
                stack.pop();
            }
        }
    }
    post.reverse();
    Ok(post)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn respects_every_edge() {
        let edges = [(3, 4), (1, 4), (3, 0), (1, 2), (0, 2)];
        let order = topological_sort_dfs(5, &edges).unwrap();
        assert_eq!(order, vec![3, 1, 4, 0, 2]);
        let position = |x: usize| order.iter().position(|&y| y == x).unwrap();
        for (u, v) in edges {
            assert!(position(u) < position(v));
        }
    }

    #[test]
    fn post_order_is_reversed() {
        // Bug guarded: returning `post` as is gives [3, 2, 1, 0] and [0, 1, 2].
        assert_eq!(
            topological_sort_dfs(4, &[(0, 1), (1, 2), (2, 3)]),
            Ok(vec![0, 1, 2, 3])
        );
        assert_eq!(
            topological_sort_dfs::<(usize, usize)>(3, &[]),
            Ok(vec![2, 1, 0])
        );
    }

    #[test]
    fn cycles_anywhere_give_an_empty_order() {
        // Bug guarded: a plain visited flag cannot tell a back edge from an
        // edge to a finished vertex; and starting only from vertex 0 misses
        // the 2 <-> 3 cycle.
        assert_eq!(
            topological_sort_dfs(4, &[(0, 1), (2, 3), (3, 2)]),
            Ok(vec![])
        );
        assert_eq!(
            topological_sort_dfs(3, &[(0, 1), (1, 1), (1, 2)]),
            Ok(vec![])
        );
        assert_eq!(
            topological_sort_dfs(4, &[(0, 1), (0, 2), (1, 3), (2, 3)]),
            Ok(vec![0, 2, 1, 3])
        );
    }

    #[test]
    fn empty_graph_long_chain_and_errors() {
        assert_eq!(topological_sort_dfs::<(usize, usize)>(0, &[]), Ok(vec![]));
        let chain: Vec<(usize, usize)> = (0..100_000).map(|i| (i, i + 1)).collect();
        let order = topological_sort_dfs(100_001, &chain).unwrap();
        assert_eq!(order, (0..=100_000).collect::<Vec<_>>());
        assert!(topological_sort_dfs(2, &[(0, 2)]).is_err());
    }
}
