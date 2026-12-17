//! # Tarjan's strongly connected components
//!
//! One DFS finds every strongly connected component (SCC). Each vertex gets
//! a discovery `index` and a `low` link: the smallest index reachable from
//! its DFS subtree using at most one edge back to a vertex that is still
//! on Tarjan's stack. A vertex whose `low` equals its own `index` is the
//! root of an SCC, and that SCC is everything above it on the stack.
//! O(V + E), one pass, no transposed graph.
//!
//! Author: Animesh Kumar Dubey

use crate::algorithms::graphutil::{adjacency, Edge};
use crate::DsaError;

/// Strongly connected components of the **directed** graph with `n`
/// vertices and `edges` (weights ignored), normalised: each component
/// sorted ascending, components ordered by their smallest vertex. A vertex
/// with only a self-loop is still a singleton. `n = 0` gives `[]`.
///
/// For each unvisited vertex (ascending), a DFS assigns
/// `index[u] = low[u] = counter++` and pushes `u` on an explicit stack.
/// For each edge `u -> v`:
/// * `v` unvisited: recurse, then `low[u] = min(low[u], low[v])`;
/// * `v` visited and **still on the stack**: `low[u] = min(low[u], index[v])`;
/// * `v` visited but already popped into a finished SCC: ignore it. (Using
///   it would wrongly glue two SCCs that are only joined one way.)
///
/// When `u` finishes with `low[u] == index[u]`, pop the stack down to `u`:
/// those vertices form one SCC.
///
/// The DFS itself also runs on an explicit frame stack (vertex, next
/// neighbour), so long paths cannot overflow the call stack. O(V + E) time
/// and space (plus O(V log V) to normalise).
///
/// # Errors
/// [`DsaError::VertexOutOfRange`] if an edge endpoint is not in `0..n`.
///
/// ```
/// use dsa::algorithms::graphordering::tarjan::tarjan;
/// let edges = [(4, 2), (2, 4), (1, 3), (3, 1), (0, 4)];
/// assert_eq!(tarjan(5, &edges)?, vec![vec![0], vec![1, 3], vec![2, 4]]);
/// # Ok::<(), dsa::DsaError>(())
/// ```
pub fn tarjan<E: Edge>(n: usize, edges: &[E]) -> Result<Vec<Vec<usize>>, DsaError> {
    let successors = adjacency(n, edges, true)?;
    let mut index: Vec<Option<usize>> = vec![None; n];
    let mut low = vec![0usize; n];
    let mut on_stack = vec![false; n];
    let mut scc_stack: Vec<usize> = Vec::new();
    let mut counter = 0;
    let mut components = Vec::new();

    for root in 0..n {
        if index[root].is_some() {
            continue;
        }
        // Frames of the simulated recursion: (vertex, next neighbour).
        let mut frames = vec![(root, 0usize)];
        index[root] = Some(counter);
        low[root] = counter;
        counter += 1;
        scc_stack.push(root);
        on_stack[root] = true;

        while let Some(top) = frames.last_mut() {
            let (u, next) = *top;
            if let Some(&v) = successors[u].get(next) {
                top.1 += 1;
                match index[v] {
                    None => {
                        // "Recurse" into v.
                        index[v] = Some(counter);
                        low[v] = counter;
                        counter += 1;
                        scc_stack.push(v);
                        on_stack[v] = true;
                        frames.push((v, 0));
                    }
                    Some(index_v) if on_stack[v] => low[u] = low[u].min(index_v),
                    Some(_) => {} // v belongs to a finished SCC
                }
                continue;
            }
            // u is finished: "return" to the parent, passing low up.
            frames.pop();
            if let Some(&(parent, _)) = frames.last() {
                low[parent] = low[parent].min(low[u]);
            }
            if Some(low[u]) == index[u] {
                // u is the root of an SCC: everything above it on the stack.
                let mut component = Vec::new();
                while let Some(w) = scc_stack.pop() {
                    on_stack[w] = false;
                    component.push(w);
                    if w == u {
                        break;
                    }
                }
                component.sort_unstable();
                components.push(component);
            }
        }
    }
    components.sort_unstable_by_key(|component| component[0]);
    Ok(components)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn classic_graph() {
        let edges = [
            (0, 1),
            (1, 2),
            (2, 0),
            (2, 3),
            (3, 4),
            (4, 5),
            (5, 3),
            (6, 5),
            (6, 7),
            (7, 6),
        ];
        assert_eq!(
            tarjan(8, &edges),
            Ok(vec![vec![0, 1, 2], vec![3, 4, 5], vec![6, 7]])
        );
    }

    #[test]
    fn edges_into_finished_components_are_ignored() {
        // Bug guarded: taking index[v] of a vertex no longer on the stack
        // would merge {3, 4} into {0, 1, 2}.
        let edges = [(3, 4), (4, 3), (0, 1), (1, 2), (2, 0), (2, 3), (5, 5)];
        assert_eq!(
            tarjan(6, &edges),
            Ok(vec![vec![0, 1, 2], vec![3, 4], vec![5]])
        );
        assert_eq!(tarjan(2, &[(0, 0), (0, 1)]), Ok(vec![vec![0], vec![1]]));
    }

    #[test]
    fn dag_and_isolated_vertices_are_singletons() {
        assert_eq!(
            tarjan(4, &[(0, 1), (0, 2), (1, 3), (2, 3)]),
            Ok(vec![vec![0], vec![1], vec![2], vec![3]])
        );
        assert_eq!(
            tarjan::<(usize, usize)>(3, &[]),
            Ok(vec![vec![0], vec![1], vec![2]])
        );
    }

    #[test]
    fn empty_graph_long_cycle_and_errors() {
        assert_eq!(tarjan::<(usize, usize)>(0, &[]), Ok(vec![]));
        let n = 50_000;
        let cycle: Vec<(usize, usize)> = (0..n).map(|i| (i, (i + 1) % n)).collect();
        assert_eq!(tarjan(n, &cycle), Ok(vec![(0..n).collect()]));
        assert!(tarjan(2, &[(0, 2)]).is_err());
    }
}
