//! # Kosaraju's strongly connected components
//!
//! A strongly connected component (SCC) is a maximal set of vertices that
//! can all reach each other. Kosaraju finds them with two DFS passes:
//! the first records finishing order on the graph, the second runs on the
//! **transposed** graph (every edge reversed) in decreasing finishing
//! time, and each tree of the second pass is one SCC. O(V + E).
//!
//! Author: Animesh Kumar Dubey

use crate::algorithms::graphutil::{adjacency, Adjacency, Edge};
use crate::DsaError;

/// Strongly connected components of the **directed** graph with `n`
/// vertices and `edges` (weights ignored), normalised: each component
/// sorted ascending, components ordered by their smallest vertex. A vertex
/// with only a self-loop is still a singleton. `n = 0` gives `[]`.
///
/// 1. DFS over `0..n` on the graph; record vertices as they **finish**.
/// 2. Reverse every edge.
/// 3. Take vertices by decreasing finishing time; each one not yet
///    assigned starts a DFS on the reversed graph, and everything it
///    reaches (and is unassigned) is one SCC.
///
/// Why it works: the vertex that finishes last lies in a "source" SCC of
/// the component graph. Reversed, that SCC becomes a sink, so the second
/// DFS from it cannot leak into any other SCC. Running the second pass on
/// the *original* graph would merge components.
///
/// Both DFS passes use explicit stacks, so long paths cannot overflow the
/// call stack. O(V + E) time and space (plus O(V log V) to normalise).
///
/// # Errors
/// [`DsaError::VertexOutOfRange`] if an edge endpoint is not in `0..n`.
///
/// ```
/// use dsa::algorithms::graphordering::kosaraju::kosaraju;
/// let edges = [(0, 1), (1, 2), (2, 0), (2, 3), (3, 4), (4, 5), (5, 3), (6, 5), (6, 7), (7, 6)];
/// assert_eq!(kosaraju(8, &edges)?, vec![vec![0, 1, 2], vec![3, 4, 5], vec![6, 7]]);
/// # Ok::<(), dsa::DsaError>(())
/// ```
pub fn kosaraju<E: Edge>(n: usize, edges: &[E]) -> Result<Vec<Vec<usize>>, DsaError> {
    let successors = adjacency(n, edges, true)?;
    // Pass 1: finishing order on the original graph.
    let mut visited = vec![false; n];
    let mut finished = Vec::with_capacity(n);
    for start in 0..n {
        if !visited[start] {
            visited[start] = true;
            let mut stack = vec![(start, 0usize)];
            while let Some(top) = stack.last_mut() {
                let (u, next) = *top;
                if let Some(&v) = successors[u].get(next) {
                    top.1 += 1;
                    if !visited[v] {
                        visited[v] = true;
                        stack.push((v, 0));
                    }
                } else {
                    finished.push(u);
                    stack.pop();
                }
            }
        }
    }
    // Pass 2: on the transposed graph, latest finisher first.
    let predecessors = transpose(&successors);
    let mut assigned = vec![false; n];
    let mut components = Vec::new();
    for &start in finished.iter().rev() {
        if assigned[start] {
            continue;
        }
        assigned[start] = true;
        let mut component = Vec::new();
        let mut stack = vec![start];
        while let Some(u) = stack.pop() {
            component.push(u);
            for &v in &predecessors[u] {
                if !assigned[v] {
                    assigned[v] = true;
                    stack.push(v);
                }
            }
        }
        component.sort_unstable();
        components.push(component);
    }
    components.sort_unstable_by_key(|component| component[0]);
    Ok(components)
}

/// The graph with every edge reversed, keeping input order per list. O(V + E).
fn transpose(successors: &Adjacency) -> Adjacency {
    let mut predecessors = vec![Vec::new(); successors.len()];
    for (u, list) in successors.iter().enumerate() {
        for &v in list {
            predecessors[v].push(u);
        }
    }
    predecessors
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn dag_gives_singletons() {
        assert_eq!(
            kosaraju(4, &[(0, 1), (0, 2), (1, 3), (2, 3)]),
            Ok(vec![vec![0], vec![1], vec![2], vec![3]])
        );
    }

    #[test]
    fn components_joined_one_way_stay_separate() {
        // Bug guarded: a second pass on the original graph would sweep
        // {3, 4} into the component of 0.
        let edges = [(3, 4), (4, 3), (0, 1), (1, 2), (2, 0), (2, 3), (5, 5)];
        assert_eq!(
            kosaraju(6, &edges),
            Ok(vec![vec![0, 1, 2], vec![3, 4], vec![5]])
        );
    }

    #[test]
    fn transpose_reverses_edges() {
        assert_eq!(
            transpose(&vec![vec![1, 2], vec![2], vec![]]),
            vec![vec![], vec![0], vec![0, 1]]
        );
    }

    #[test]
    fn empty_graph_long_cycle_and_errors() {
        assert_eq!(kosaraju::<(usize, usize)>(0, &[]), Ok(vec![]));
        let n = 50_000;
        let cycle: Vec<(usize, usize)> = (0..n).map(|i| (i, (i + 1) % n)).collect();
        assert_eq!(kosaraju(n, &cycle), Ok(vec![(0..n).collect()]));
        assert!(kosaraju(2, &[(0, 2)]).is_err());
    }
}
