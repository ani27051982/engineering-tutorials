//! # Floyd-Warshall all-pairs shortest paths
//!
//! The shortest distance between **every** pair of vertices, in one triple
//! loop. After processing intermediate vertex `k`, `d[i][j]` is the
//! shortest path from `i` to `j` that only passes through vertices
//! `0..=k`. Negative weights are fine; a negative cycle shows up as a
//! negative `d[i][i]`. O(V³) time, O(V²) space.
//!
//! Author: Animesh Kumar Dubey

use super::error::ShortestPathError;
use crate::algorithms::graphutil::check_vertex;

/// All-pairs shortest distances of the graph with `n` vertices and signed
/// weighted `edges` `(u, v, w)`.
///
/// `result[i][j]` is the shortest distance from `i` to `j`, or `None` if
/// `j` is unreachable from `i`; `result[i][i]` is `Some(0)`.
///
/// 1. Start with `d[i][i] = 0` and everything else `None` (= infinity).
/// 2. Each edge sets `d[u][v] = min(d[u][v], w)` (both directions if
///    undirected): parallel edges keep the cheapest, a positive self-loop
///    never beats 0, a negative one makes `d[u][u] < 0`.
/// 3. For every `k` (the **outermost** loop), every `i`, every `j`: try
///    going through `k`, `d[i][j] = min(d[i][j], d[i][k] + d[k][j])`.
///    Putting `k` inside would use paths through `k` before they are final.
/// 4. If any `d[i][i] < 0`, some cycle has negative weight: error, for the
///    whole call, even if some vertices cannot reach the cycle (one simple
///    rule).
///
/// O(V³) time, O(V²) space. Sums saturate at the `i64` limits.
///
/// # Errors
/// * [`ShortestPathError::Input`] if an edge endpoint is not in `0..n`.
/// * [`ShortestPathError::NegativeCycle`] if any cycle has negative weight.
///
/// ```
/// use dsa::algorithms::shortestpath::floydwarshall::floyd_warshall;
/// let edges = [(0, 1, 5), (0, 3, 10), (1, 2, 3), (2, 3, 1)];
/// let d = floyd_warshall(4, &edges, true)?;
/// assert_eq!(d[0], vec![Some(0), Some(5), Some(8), Some(9)]);
/// assert_eq!(d[3], vec![None, None, None, Some(0)]);
/// # Ok::<(), dsa::algorithms::shortestpath::error::ShortestPathError>(())
/// ```
pub fn floyd_warshall(
    n: usize,
    edges: &[(usize, usize, i64)],
    directed: bool,
) -> Result<Vec<Vec<Option<i64>>>, ShortestPathError> {
    let mut d: Vec<Vec<Option<i64>>> = vec![vec![None; n]; n];
    for (i, row) in d.iter_mut().enumerate() {
        row[i] = Some(0);
    }
    for &(u, v, w) in edges {
        check_vertex(u, n)?;
        check_vertex(v, n)?;
        keep_minimum(&mut d[u][v], w);
        if !directed {
            keep_minimum(&mut d[v][u], w);
        }
    }
    for k in 0..n {
        // Row k does not change while k is the intermediate vertex
        // (d[k][j] vs d[k][k] + d[k][j] with d[k][k] = 0), so a snapshot of
        // it is safe. If d[k][k] < 0 the graph has a negative cycle, which
        // the check below reports anyway.
        let through_k = d[k].clone();
        for row in d.iter_mut() {
            // None + anything is still None (infinity), so skip early.
            let Some(i_to_k) = row[k] else { continue };
            for (i_to_j, k_to_j) in row.iter_mut().zip(&through_k) {
                if let Some(k_to_j) = k_to_j {
                    keep_minimum(i_to_j, i_to_k.saturating_add(*k_to_j));
                }
            }
        }
    }
    if (0..n).any(|i| d[i][i].is_some_and(|x| x < 0)) {
        return Err(ShortestPathError::NegativeCycle);
    }
    Ok(d)
}

/// `*slot = min(*slot, candidate)`, where `None` means infinity.
fn keep_minimum(slot: &mut Option<i64>, candidate: i64) {
    if slot.is_none_or(|current| candidate < current) {
        *slot = Some(candidate);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn undirected_graph_is_symmetric() {
        let edges = [(0, 1, 1), (1, 2, 2), (2, 3, 3), (0, 3, 10)];
        let d = floyd_warshall(4, &edges, false).unwrap();
        assert_eq!(d[0], vec![Some(0), Some(1), Some(3), Some(6)]);
        for (i, row) in d.iter().enumerate() {
            for (j, value) in row.iter().enumerate() {
                assert_eq!(*value, d[j][i]);
            }
        }
    }

    #[test]
    fn negative_edges_without_a_cycle() {
        let edges = [(0, 1, 4), (1, 2, -2), (0, 2, 3)];
        assert_eq!(
            floyd_warshall(3, &edges, true),
            Ok(vec![
                vec![Some(0), Some(4), Some(2)],
                vec![None, Some(0), Some(-2)],
                vec![None, None, Some(0)],
            ])
        );
    }

    #[test]
    fn self_loops_and_parallel_edges() {
        assert_eq!(
            floyd_warshall(2, &[(0, 0, 7), (0, 1, 9), (0, 1, 4)], true),
            Ok(vec![vec![Some(0), Some(4)], vec![None, Some(0)]])
        );
    }

    #[test]
    fn any_negative_cycle_is_an_error() {
        let cycle = [(0, 1, 1), (1, 2, -1), (2, 0, -1)];
        assert_eq!(
            floyd_warshall(3, &cycle, true),
            Err(ShortestPathError::NegativeCycle)
        );
        // Vertex 0 cannot reach this cycle, but the rule is global.
        let far = [(1, 2, -2), (2, 1, 1)];
        assert_eq!(
            floyd_warshall(3, &far, true),
            Err(ShortestPathError::NegativeCycle)
        );
        assert_eq!(
            floyd_warshall(2, &[(0, 1, -1)], false),
            Err(ShortestPathError::NegativeCycle)
        );
    }

    #[test]
    fn empty_graph_and_errors() {
        assert_eq!(floyd_warshall(0, &[], true), Ok(vec![]));
        assert_eq!(floyd_warshall(1, &[], false), Ok(vec![vec![Some(0)]]));
        assert!(matches!(
            floyd_warshall(2, &[(0, 2, 1)], true),
            Err(ShortestPathError::Input(_))
        ));
    }
}
