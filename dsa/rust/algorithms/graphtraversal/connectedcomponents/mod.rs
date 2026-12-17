//! # Connected components
//!
//! Split an undirected graph into its connected pieces: two vertices are in
//! the same component when a path joins them. Run a BFS from every vertex
//! that no earlier BFS reached; each BFS collects one component. O(V + E).
//!
//! Author: Animesh Kumar Dubey

use crate::algorithms::graphutil::{adjacency, Edge};
use crate::datastructures::queue::Queue;
use crate::DsaError;

/// The connected components of the graph with `n` vertices and `edges`,
/// treating every edge as **undirected** (weights are ignored). Isolated
/// vertices are singleton components.
///
/// The output is normalised so it does not depend on traversal order:
/// each component is sorted ascending and the components are ordered by
/// their smallest vertex. The second rule comes for free here, because the
/// outer loop starts each BFS at the smallest vertex not yet reached.
/// `n = 0` gives `[]`.
///
/// O(V + E) for the BFS passes plus O(V log V) to sort the components;
/// O(V + E) space. The BFS uses the tutorial
/// [`Queue`].
///
/// # Errors
/// [`DsaError::VertexOutOfRange`] if an edge endpoint is not in `0..n`.
///
/// ```
/// use dsa::algorithms::graphtraversal::connectedcomponents::connected_components;
/// let edges = [(5, 3), (4, 0), (0, 2), (1, 5)];
/// assert_eq!(connected_components(6, &edges)?, vec![vec![0, 2, 4], vec![1, 3, 5]]);
/// # Ok::<(), dsa::DsaError>(())
/// ```
pub fn connected_components<E: Edge>(n: usize, edges: &[E]) -> Result<Vec<Vec<usize>>, DsaError> {
    let neighbours = adjacency(n, edges, false)?;
    let mut seen = vec![false; n];
    let mut components = Vec::new();
    for start in 0..n {
        if seen[start] {
            continue;
        }
        // BFS from `start`; mark when enqueued so nothing enters twice.
        let mut component = Vec::new();
        let mut queue = Queue::new();
        seen[start] = true;
        queue.enqueue(start);
        while let Ok(u) = queue.dequeue() {
            component.push(u);
            for &v in &neighbours[u] {
                if !seen[v] {
                    seen[v] = true;
                    queue.enqueue(v);
                }
            }
        }
        component.sort_unstable();
        components.push(component);
    }
    Ok(components)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn isolated_vertices_are_singletons() {
        assert_eq!(
            connected_components(5, &[(3, 1)]),
            Ok(vec![vec![0], vec![1, 3], vec![2], vec![4]])
        );
        assert_eq!(
            connected_components(3, &[(1, 1)]),
            Ok(vec![vec![0], vec![1], vec![2]])
        );
    }

    #[test]
    fn components_are_normalised() {
        let edges = [(6, 2), (2, 4), (5, 1), (3, 0)];
        assert_eq!(
            connected_components(7, &edges),
            Ok(vec![vec![0, 3], vec![1, 5], vec![2, 4, 6]])
        );
    }

    #[test]
    fn edge_direction_does_not_matter() {
        // (1, 0) is read as undirected, so 0 reaches 1.
        assert_eq!(
            connected_components(3, &[(1, 0), (2, 1)]),
            Ok(vec![vec![0, 1, 2]])
        );
    }

    #[test]
    fn empty_graph_and_errors() {
        assert_eq!(connected_components::<(usize, usize)>(0, &[]), Ok(vec![]));
        assert!(connected_components(3, &[(0, 3)]).is_err());
    }
}
