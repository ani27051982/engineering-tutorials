//! # Cycle detection
//!
//! Does a graph contain a cycle? The answer needs a different test for
//! directed and undirected graphs, and both are subtle in a multigraph
//! (self-loops and parallel edges):
//!
//! * **Directed**: three-colour DFS. A vertex is WHITE (unseen), GREY (on
//!   the current DFS path) or BLACK (finished). An edge to a GREY vertex
//!   closes a cycle; an edge to a BLACK vertex does not (diamond
//!   `0→1→3, 0→2→3`).
//! * **Undirected**: DFS that ignores only the *edge* it arrived by. Any
//!   other edge to an already visited vertex closes a cycle, including a
//!   parallel copy of the arrival edge (a 2-cycle in a multigraph) and a
//!   self-loop.
//!
//! Both are O(V + E) time and O(V + E) space, and both start a DFS from
//! every unvisited vertex, so a cycle that vertex 0 cannot reach is found.
//!
//! Author: Animesh Kumar Dubey

use crate::algorithms::graphutil::{adjacency, check_vertex, Edge};
use crate::DsaError;

/// `true` if the graph with `n` vertices and `edges` has a cycle (edge
/// weights are ignored). A self-loop is a cycle; in an undirected graph two
/// parallel edges between the same pair are a cycle too, a single edge is
/// not.
///
/// The DFS uses an explicit stack (vertex, next neighbour) instead of
/// recursion, so a long path cannot overflow the call stack. O(V + E) time
/// and space.
///
/// # Errors
/// [`DsaError::VertexOutOfRange`] if an edge endpoint is not in `0..n`.
///
/// ```
/// use dsa::algorithms::graphtraversal::cycledetection::has_cycle;
/// let diamond = [(0, 1), (0, 2), (1, 3), (2, 3)];
/// assert!(!has_cycle(4, &diamond, true)?);  // directed: no way back
/// assert!(has_cycle(4, &diamond, false)?);  // undirected: 0-1-3-2-0
/// assert!(has_cycle(2, &[(0, 1), (0, 1)], false)?); // parallel edges
/// # Ok::<(), dsa::DsaError>(())
/// ```
pub fn has_cycle<E: Edge>(n: usize, edges: &[E], directed: bool) -> Result<bool, DsaError> {
    if directed {
        Ok(directed_has_cycle(&adjacency(n, edges, true)?))
    } else {
        Ok(undirected_has_cycle(n, edges)?)
    }
}

/// Colours of the three-colour DFS.
#[derive(Clone, Copy, PartialEq, Eq)]
enum Colour {
    /// Not visited yet.
    White,
    /// On the current DFS path (started, not finished).
    Grey,
    /// Finished: every vertex reachable from it has been explored.
    Black,
}

/// Three-colour DFS from every WHITE vertex in ascending order. O(V + E).
fn directed_has_cycle(successors: &[Vec<usize>]) -> bool {
    let mut colour = vec![Colour::White; successors.len()];
    for start in 0..successors.len() {
        if colour[start] != Colour::White {
            continue;
        }
        // Each frame is (vertex, index of the next successor to try).
        let mut stack = vec![(start, 0)];
        colour[start] = Colour::Grey;
        while let Some(&mut (u, ref mut next)) = stack.last_mut() {
            if let Some(&v) = successors[u].get(*next) {
                *next += 1;
                match colour[v] {
                    // Back edge to the current path (a self-loop included).
                    Colour::Grey => return true,
                    Colour::White => {
                        colour[v] = Colour::Grey;
                        stack.push((v, 0));
                    }
                    // Cross or forward edge to a finished vertex: no cycle.
                    Colour::Black => {}
                }
            } else {
                colour[u] = Colour::Black;
                stack.pop();
            }
        }
    }
    false
}

/// DFS that remembers the id of the edge it arrived by. O(V + E).
fn undirected_has_cycle<E: Edge>(n: usize, edges: &[E]) -> Result<bool, DsaError> {
    // incident[u] = (neighbour, edge id) in input order. An undirected
    // self-loop is listed twice under the same id, like in graphutil.
    let mut incident: Vec<Vec<(usize, usize)>> = vec![Vec::new(); n];
    for (id, edge) in edges.iter().enumerate() {
        let (u, v) = edge.endpoints();
        check_vertex(u, n)?;
        check_vertex(v, n)?;
        incident[u].push((v, id));
        incident[v].push((u, id));
    }
    let mut visited = vec![false; n];
    for start in 0..n {
        if visited[start] {
            continue;
        }
        visited[start] = true;
        // Frames are (vertex, edge id it was reached by, next index).
        let mut stack: Vec<(usize, Option<usize>, usize)> = vec![(start, None, 0)];
        while let Some(&mut (u, arrived_by, ref mut next)) = stack.last_mut() {
            let Some(&(v, id)) = incident[u].get(*next) else {
                stack.pop();
                continue;
            };
            *next += 1;
            if Some(id) == arrived_by {
                continue; // walking the same edge back is not a cycle
            }
            if visited[v] {
                // Undirected DFS has no cross edges: any other edge to a
                // visited vertex leads back to the current path.
                return Ok(true);
            }
            visited[v] = true;
            stack.push((v, Some(id), 0));
        }
    }
    Ok(false)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn directed_cases() {
        assert_eq!(has_cycle(3, &[(0, 1), (1, 2), (2, 0)], true), Ok(true));
        assert_eq!(has_cycle(4, &[(0, 1), (1, 2), (2, 3)], true), Ok(false));
        assert_eq!(has_cycle(2, &[(0, 1), (1, 0)], true), Ok(true));
        assert_eq!(has_cycle(2, &[(0, 1), (1, 1)], true), Ok(true));
    }

    #[test]
    fn directed_edge_to_finished_vertex_is_not_a_cycle() {
        // Bug guarded: a plain "visited" flag reports the diamond and this
        // cross edge (2 -> 1 after 1 is finished) as cycles.
        let diamond = [(0, 1), (0, 2), (1, 3), (2, 3)];
        assert_eq!(has_cycle(4, &diamond, true), Ok(false));
        let cross = [(0, 1), (2, 1), (2, 3), (3, 0)];
        assert_eq!(has_cycle(4, &cross, true), Ok(false));
    }

    #[test]
    fn undirected_parent_edge_versus_parallel_edge() {
        // A single edge is walked back to the parent: no cycle.
        assert_eq!(has_cycle(2, &[(0, 1)], false), Ok(false));
        // A second, parallel edge is a different edge: a 2-cycle.
        assert_eq!(has_cycle(2, &[(0, 1), (0, 1)], false), Ok(true));
        assert_eq!(has_cycle(2, &[(1, 1)], false), Ok(true));
        let tree = [(0, 1), (0, 2), (1, 3), (1, 4)];
        assert_eq!(has_cycle(5, &tree, false), Ok(false));
    }

    #[test]
    fn cycles_outside_the_component_of_vertex_zero_are_found() {
        assert_eq!(has_cycle(4, &[(0, 1), (2, 3), (3, 2)], true), Ok(true));
        let second = [(0, 1), (2, 3), (3, 4), (4, 5), (5, 3)];
        assert_eq!(has_cycle(6, &second, false), Ok(true));
    }

    #[test]
    fn empty_graphs_and_errors() {
        assert_eq!(has_cycle::<(usize, usize)>(0, &[], false), Ok(false));
        assert_eq!(has_cycle::<(usize, usize)>(3, &[], true), Ok(false));
        assert!(has_cycle(2, &[(0, 5)], true).is_err());
        assert!(has_cycle(2, &[(0, 5)], false).is_err());
    }

    #[test]
    fn a_long_path_does_not_overflow_the_stack() {
        let path: Vec<(usize, usize)> = (0..100_000).map(|i| (i, i + 1)).collect();
        assert_eq!(has_cycle(100_001, &path, true), Ok(false));
        assert_eq!(has_cycle(100_001, &path, false), Ok(false));
    }
}
