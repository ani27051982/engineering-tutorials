//! # Bellman-Ford shortest paths
//!
//! Single-source shortest paths that, unlike Dijkstra, allow **negative**
//! edge weights. Relax every edge, `V − 1` times over: a shortest path has
//! at most `V − 1` edges, and round `k` has found every shortest path of
//! at most `k` edges. If one more round still improves something, a
//! negative cycle is reachable and no shortest path exists. O(V · E).
//!
//! Author: Animesh Kumar Dubey

use super::error::ShortestPathError;
use crate::algorithms::graphutil::check_vertex;

/// Shortest distances from `source` over `n` vertices and signed weighted
/// `edges` `(u, v, w)`.
///
/// `result[v]` is the smallest total weight of a path `source -> v`, or
/// `None` if `v` is unreachable. (`-1` cannot mean "unreachable" here:
/// it is a perfectly good distance once weights can be negative.)
///
/// An undirected edge is two arcs, `u -> v` and `v -> u`, so a negative
/// undirected edge is already a negative cycle (walk it back and forth).
/// Each round relaxes the arcs in edge order and never from an unreachable
/// vertex (`None + w` is not a number); rounds stop early when nothing
/// changes. A negative cycle that `source` cannot reach does not matter:
/// its vertices simply stay `None`.
///
/// O(V · E) time, O(V + E) space. Sums saturate at the `i64` limits
/// instead of overflowing.
///
/// # Errors
/// * [`ShortestPathError::Input`] if `source` or an edge endpoint is not in
///   `0..n` (checked before any work).
/// * [`ShortestPathError::NegativeCycle`] if a negative cycle is reachable
///   from `source`.
///
/// ```
/// use dsa::algorithms::shortestpath::bellmanford::bellman_ford;
/// let edges = [(0, 1, 4), (0, 2, 5), (1, 2, -3), (2, 3, 2)];
/// assert_eq!(bellman_ford(5, &edges, true, 0)?, vec![Some(0), Some(4), Some(1), Some(3), None]);
/// assert!(bellman_ford(2, &[(0, 1, 1), (1, 0, -2)], true, 0).is_err());
/// # Ok::<(), dsa::algorithms::shortestpath::error::ShortestPathError>(())
/// ```
pub fn bellman_ford(
    n: usize,
    edges: &[(usize, usize, i64)],
    directed: bool,
    source: usize,
) -> Result<Vec<Option<i64>>, ShortestPathError> {
    check_vertex(source, n)?;
    let mut arcs = Vec::with_capacity(edges.len() * if directed { 1 } else { 2 });
    for &(u, v, w) in edges {
        check_vertex(u, n)?;
        check_vertex(v, n)?;
        arcs.push((u, v, w));
        if !directed {
            arcs.push((v, u, w));
        }
    }
    let mut distance: Vec<Option<i64>> = vec![None; n];
    distance[source] = Some(0);
    // Round k finds every shortest path with at most k arcs.
    for _ in 1..n {
        if !relax_all(&arcs, &mut distance) {
            break; // Nothing changed, so nothing will.
        }
    }
    // A shortest path never needs n arcs; improving now means a cycle of
    // negative weight is reachable.
    if relax_all(&arcs, &mut distance) {
        return Err(ShortestPathError::NegativeCycle);
    }
    Ok(distance)
}

/// One round: relaxes every arc in order; returns `true` if any distance
/// improved. O(E).
fn relax_all(arcs: &[(usize, usize, i64)], distance: &mut [Option<i64>]) -> bool {
    let mut changed = false;
    for &(u, v, w) in arcs {
        // Skip unreachable tails: there is no distance to extend.
        let Some(to_u) = distance[u] else { continue };
        let candidate = to_u.saturating_add(w);
        if distance[v].is_none_or(|best| candidate < best) {
            distance[v] = Some(candidate);
            changed = true;
        }
    }
    changed
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::DsaError;

    #[test]
    fn handles_negative_edges_and_negative_distances() {
        let edges = [(0, 1, 4), (0, 2, 5), (1, 2, -3), (2, 3, 2)];
        assert_eq!(
            bellman_ford(4, &edges, true, 0),
            Ok(vec![Some(0), Some(4), Some(1), Some(3)])
        );
        assert_eq!(
            bellman_ford(2, &[(0, 1, -1)], true, 0),
            Ok(vec![Some(0), Some(-1)])
        );
    }

    #[test]
    fn needs_several_rounds_when_edges_are_listed_backwards() {
        // Bug guarded: a single pass only fixes vertex 1 here.
        let edges = [(3, 4, 1), (2, 3, 1), (1, 2, 1), (0, 1, 1)];
        assert_eq!(
            bellman_ford(5, &edges, true, 0),
            Ok(vec![Some(0), Some(1), Some(2), Some(3), Some(4)])
        );
    }

    #[test]
    fn reachable_negative_cycles_are_errors() {
        let cycle = [(0, 1, 1), (1, 2, -1), (2, 3, -1), (3, 1, -1)];
        assert_eq!(
            bellman_ford(4, &cycle, true, 0),
            Err(ShortestPathError::NegativeCycle)
        );
        assert_eq!(
            bellman_ford(2, &[(0, 1, 3), (1, 1, -1)], true, 0),
            Err(ShortestPathError::NegativeCycle)
        );
        // Undirected: walking the negative edge back and forth is a cycle.
        assert_eq!(
            bellman_ford(3, &[(0, 1, 2), (1, 2, -1)], false, 0),
            Err(ShortestPathError::NegativeCycle)
        );
    }

    #[test]
    fn unreachable_negative_cycles_are_ignored() {
        // Bug guarded: relaxing from an unreachable vertex would treat
        // "infinity + negative" as a real distance.
        let edges = [(0, 1, 1), (2, 3, -1), (3, 2, -1)];
        assert_eq!(
            bellman_ford(4, &edges, true, 0),
            Ok(vec![Some(0), Some(1), None, None])
        );
    }

    #[test]
    fn zero_weight_cycles_are_fine() {
        let edges = [(0, 1, 1), (1, 2, 0), (2, 1, 0)];
        assert_eq!(
            bellman_ford(3, &edges, true, 0),
            Ok(vec![Some(0), Some(1), Some(1)])
        );
    }

    #[test]
    fn invalid_vertices_are_errors() {
        assert_eq!(
            bellman_ford(2, &[], true, 5),
            Err(ShortestPathError::Input(DsaError::VertexOutOfRange {
                vertex: 5,
                vertex_count: 2
            }))
        );
        assert!(bellman_ford(2, &[(0, 2, 1)], true, 0).is_err());
        assert_eq!(bellman_ford(1, &[], true, 0), Ok(vec![Some(0)]));
    }
}
