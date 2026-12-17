//! # Bipartite check (two-colouring)
//!
//! A graph is bipartite when its vertices can be split into two groups so
//! that every edge joins the two groups, which is the same as colouring
//! every vertex 0 or 1 with no edge between equal colours. BFS colours
//! each component level by level (neighbours get the opposite colour);
//! an edge between two equal colours means an odd cycle, and then no
//! colouring exists. O(V + E).
//!
//! Author: Animesh Kumar Dubey

use crate::algorithms::graphutil::{adjacency, Edge};
use crate::datastructures::queue::Queue;
use crate::DsaError;

/// `true` if the graph (edges treated as **undirected**, weights ignored)
/// can be two-coloured. A self-loop makes it non-bipartite; the empty
/// graph is bipartite. O(V + E).
///
/// # Errors
/// [`DsaError::VertexOutOfRange`] if an edge endpoint is not in `0..n`.
///
/// ```
/// use dsa::algorithms::graphtraversal::bipartitecheck::is_bipartite;
/// assert!(is_bipartite(4, &[(0, 1), (1, 2), (2, 3), (3, 0)])?);  // even cycle
/// assert!(!is_bipartite(3, &[(0, 1), (1, 2), (2, 0)])?);         // odd cycle
/// # Ok::<(), dsa::DsaError>(())
/// ```
pub fn is_bipartite<E: Edge>(n: usize, edges: &[E]) -> Result<bool, DsaError> {
    Ok(bipartite_coloring(n, edges)?.is_some())
}

/// A two-colouring (`0`/`1` per vertex) of the graph with edges treated as
/// **undirected**, or `None` if the graph is not bipartite. (The shared
/// fixtures write "not bipartite" as `[]`; `Option` keeps that apart from
/// the valid empty colouring of a graph with no vertices.)
///
/// **Canonical form**: the smallest vertex of each component gets colour
/// 0 (components are started in ascending vertex order). A connected
/// bipartite graph has exactly two colourings, mirror images of each
/// other, so this pins down one, whatever the traversal order.
///
/// O(V + E) time and space; the BFS uses the tutorial
/// [`Queue`].
///
/// # Errors
/// [`DsaError::VertexOutOfRange`] if an edge endpoint is not in `0..n`.
///
/// ```
/// use dsa::algorithms::graphtraversal::bipartitecheck::bipartite_coloring;
/// let k23 = [(0, 2), (0, 3), (0, 4), (1, 2), (1, 3), (1, 4)];
/// assert_eq!(bipartite_coloring(5, &k23)?, Some(vec![0, 0, 1, 1, 1]));
/// assert_eq!(bipartite_coloring(2, &[(0, 0)])?, None); // self-loop
/// # Ok::<(), dsa::DsaError>(())
/// ```
pub fn bipartite_coloring<E: Edge>(n: usize, edges: &[E]) -> Result<Option<Vec<u8>>, DsaError> {
    let neighbours = adjacency(n, edges, false)?;
    let mut colour: Vec<Option<u8>> = vec![None; n];
    for start in 0..n {
        if colour[start].is_some() {
            continue;
        }
        colour[start] = Some(0);
        let mut queue = Queue::new();
        queue.enqueue(start);
        while let Ok(u) = queue.dequeue() {
            let mine = colour[u].unwrap_or(0); // every queued vertex is coloured
            for &v in &neighbours[u] {
                match colour[v] {
                    None => {
                        colour[v] = Some(1 - mine);
                        queue.enqueue(v);
                    }
                    // Same colour on both ends: an odd cycle (or a self-loop).
                    Some(theirs) if theirs == mine => return Ok(None),
                    Some(_) => {}
                }
            }
        }
    }
    Ok(Some(colour.into_iter().map(|c| c.unwrap_or(0)).collect()))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn colours_trees_and_even_cycles() {
        let tree = [(0, 1), (0, 2), (1, 3), (1, 4), (2, 5)];
        assert_eq!(
            bipartite_coloring(6, &tree),
            Ok(Some(vec![0, 1, 1, 0, 0, 0]))
        );
        let square = [(0, 1), (1, 2), (2, 3), (3, 0)];
        assert_eq!(bipartite_coloring(4, &square), Ok(Some(vec![0, 1, 0, 1])));
    }

    #[test]
    fn smallest_vertex_of_each_component_gets_colour_zero() {
        assert_eq!(
            bipartite_coloring(4, &[(3, 2), (2, 1), (1, 0)]),
            Ok(Some(vec![0, 1, 0, 1]))
        );
        assert_eq!(
            bipartite_coloring(5, &[(1, 2), (3, 4)]),
            Ok(Some(vec![0, 0, 1, 0, 1]))
        );
    }

    #[test]
    fn odd_cycle_in_a_later_component_is_found() {
        // Bug guarded: colouring only the component of vertex 0.
        let edges = [(0, 1), (2, 3), (3, 4), (4, 2), (5, 2)];
        assert_eq!(bipartite_coloring(6, &edges), Ok(None));
        assert_eq!(is_bipartite(6, &edges), Ok(false));
    }

    #[test]
    fn multigraph_edges() {
        assert_eq!(
            bipartite_coloring(2, &[(0, 1), (1, 0)]),
            Ok(Some(vec![0, 1]))
        );
        assert_eq!(is_bipartite(2, &[(0, 1), (0, 0)]), Ok(false));
    }

    #[test]
    fn empty_graph_is_bipartite_and_errors() {
        assert_eq!(
            bipartite_coloring::<(usize, usize)>(0, &[]),
            Ok(Some(vec![]))
        );
        assert_eq!(is_bipartite::<(usize, usize)>(0, &[]), Ok(true));
        assert!(is_bipartite(2, &[(0, 2)]).is_err());
    }
}
