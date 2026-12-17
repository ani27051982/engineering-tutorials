//! # Graph: adjacency list and adjacency matrix
//!
//! A graph is a set of vertices joined by edges. This lesson stores a
//! **simple, unweighted** graph on vertices `0..n` (no self-loops, no
//! parallel edges), either **directed** (an edge `u → v` is one-way) or
//! **undirected** (an edge joins both ways and is counted once).
//!
//! The two classic representations implement the same [`Graph`] trait, so
//! code written against the trait works with either one:
//!
//! * [`adjacencylist`]: for every vertex, the list of its neighbours. Space
//!   O(V + E); iterating a vertex's neighbours is O(degree), but testing one
//!   edge means scanning a list.
//! * [`adjacencymatrix`]: an `n × n` table of booleans. Testing or changing
//!   one edge is O(1), but space is O(V²) and listing neighbours is O(V)
//!   even for a vertex with none.
//!
//! | Operation | List | Matrix |
//! |---|---|---|
//! | `add_edge`, `remove_edge`, `has_edge` | O(deg) | O(1) |
//! | `neighbors` (sorted) | O(deg log deg) | O(V) |
//! | `degree` | O(deg log deg) | O(V) |
//! | `in_degree` | O(V + E) | O(V) |
//! | `edges` | O(V + E) (plus sorting) | O(V²) |
//! | space | O(V + E) | O(V²) |
//!
//! Rule of thumb: sparse graphs (E much smaller than V², like road maps or
//! social networks) want a list; small or dense graphs, or algorithms that
//! ask "is there an edge u–v?" in a loop (Floyd–Warshall), want a matrix.
//!
//! Both types answer in **sorted** order (`neighbors` ascending, `edges`
//! lexicographic) so that they agree exactly. The graph *algorithms* in
//! `algorithms/` use `algorithms::graphutil` adjacency lists instead, which
//! keep edge insertion order; the two are deliberately different.
//!
//! Author: Animesh Kumar Dubey

pub mod adjacencylist;
pub mod adjacencymatrix;

use std::fmt;

/// Why a graph operation failed.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum GraphError {
    /// A vertex id was not in `0..vertex_count`.
    VertexOutOfRange {
        /// The vertex id that was passed in.
        vertex: usize,
        /// How many vertices the graph has.
        vertex_count: usize,
    },
    /// `add_edge(v, v)`: a simple graph has no self-loops (and the matrix
    /// diagonal could not tell a loop from a vertex's own cell anyway).
    SelfLoop {
        /// The vertex that would loop to itself.
        vertex: usize,
    },
}

impl fmt::Display for GraphError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            GraphError::VertexOutOfRange {
                vertex,
                vertex_count,
            } => write!(f, "vertex {vertex} is not in 0..{vertex_count}"),
            GraphError::SelfLoop { vertex } => {
                write!(
                    f,
                    "a simple graph cannot have the self-loop {vertex}-{vertex}"
                )
            }
        }
    }
}

impl std::error::Error for GraphError {}

/// The interface shared by both representations.
///
/// Vertices are `0..vertex_count()`, fixed at construction. Every method
/// that takes a vertex fails with [`GraphError::VertexOutOfRange`] for a
/// bad one, and changes nothing when it fails.
///
/// ```
/// use dsa::datastructures::graph::adjacencylist::AdjacencyListGraph;
/// use dsa::datastructures::graph::adjacencymatrix::AdjacencyMatrixGraph;
/// use dsa::datastructures::graph::Graph;
///
/// fn triangle(g: &mut impl Graph) {
///     g.add_edge(0, 1).unwrap();
///     g.add_edge(1, 2).unwrap();
///     g.add_edge(2, 0).unwrap();
/// }
///
/// let mut list = AdjacencyListGraph::new(4, false);
/// let mut matrix = AdjacencyMatrixGraph::new(4, false);
/// triangle(&mut list);
/// triangle(&mut matrix);
/// assert_eq!(list.edges(), vec![(0, 1), (0, 2), (1, 2)]);
/// assert_eq!(list.edges(), matrix.edges());
/// assert_eq!(matrix.neighbors(2), Ok(vec![0, 1]));
/// assert_eq!(list.add_edge(1, 0), Ok(false)); // undirected: already there
/// ```
pub trait Graph {
    /// Number of vertices `n`. O(1).
    fn vertex_count(&self) -> usize;

    /// Number of edges; an undirected edge counts once. O(1).
    fn edge_count(&self) -> usize;

    /// `true` for a directed graph.
    fn is_directed(&self) -> bool;

    /// Adds the edge `u → v` (and `v → u` when undirected). Returns `false`
    /// if it already existed: for an undirected graph `add_edge(3, 0)` after
    /// `add_edge(0, 3)` is `false`.
    ///
    /// # Errors
    /// [`GraphError::VertexOutOfRange`]; [`GraphError::SelfLoop`] when
    /// `u == v`.
    fn add_edge(&mut self, u: usize, v: usize) -> Result<bool, GraphError>;

    /// Removes the edge `u → v` (both directions when undirected). Returns
    /// whether it existed.
    ///
    /// # Errors
    /// [`GraphError::VertexOutOfRange`].
    fn remove_edge(&mut self, u: usize, v: usize) -> Result<bool, GraphError>;

    /// `true` if the edge `u → v` exists.
    ///
    /// # Errors
    /// [`GraphError::VertexOutOfRange`].
    fn has_edge(&self, u: usize, v: usize) -> Result<bool, GraphError>;

    /// The neighbours of `u` in ascending order (out-neighbours when
    /// directed).
    ///
    /// # Errors
    /// [`GraphError::VertexOutOfRange`].
    fn neighbors(&self, u: usize) -> Result<Vec<usize>, GraphError>;

    /// Undirected: the number of neighbours. Directed: the out-degree.
    ///
    /// # Errors
    /// [`GraphError::VertexOutOfRange`].
    fn degree(&self, u: usize) -> Result<usize, GraphError> {
        Ok(self.neighbors(u)?.len())
    }

    /// Directed: the number of edges into `u`. Undirected: same as
    /// [`degree`](Graph::degree). The default asks `has_edge(v, u)` for
    /// every `v`; a representation may do better.
    ///
    /// # Errors
    /// [`GraphError::VertexOutOfRange`].
    fn in_degree(&self, u: usize) -> Result<usize, GraphError> {
        check_vertex(u, self.vertex_count())?;
        let mut count = 0;
        for v in 0..self.vertex_count() {
            count += usize::from(self.has_edge(v, u)?);
        }
        Ok(count)
    }

    /// Every edge as `(u, v)`, sorted; an undirected edge appears once, with
    /// `u < v`.
    fn edges(&self) -> Vec<(usize, usize)> {
        let mut out = Vec::with_capacity(self.edge_count());
        for u in 0..self.vertex_count() {
            for v in self.neighbors(u).unwrap_or_default() {
                if self.is_directed() || u < v {
                    out.push((u, v));
                }
            }
        }
        out
    }
}

/// `Ok(())` if `vertex` is in `0..vertex_count`.
fn check_vertex(vertex: usize, vertex_count: usize) -> Result<(), GraphError> {
    if vertex < vertex_count {
        Ok(())
    } else {
        Err(GraphError::VertexOutOfRange {
            vertex,
            vertex_count,
        })
    }
}

/// Checks both endpoints of an edge that is about to be added.
fn check_new_edge(u: usize, v: usize, vertex_count: usize) -> Result<(), GraphError> {
    check_vertex(u, vertex_count)?;
    check_vertex(v, vertex_count)?;
    if u == v {
        return Err(GraphError::SelfLoop { vertex: u });
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::adjacencylist::AdjacencyListGraph;
    use super::adjacencymatrix::AdjacencyMatrixGraph;
    use super::*;

    /// Runs the same script on both representations and checks they agree.
    fn both(n: usize, directed: bool, script: impl Fn(&mut dyn Graph) -> Vec<String>) {
        let mut list = AdjacencyListGraph::new(n, directed);
        let mut matrix = AdjacencyMatrixGraph::new(n, directed);
        assert_eq!(script(&mut list), script(&mut matrix));
    }

    #[test]
    fn errors_name_the_problem() {
        let e = GraphError::VertexOutOfRange {
            vertex: 5,
            vertex_count: 3,
        };
        assert_eq!(e.to_string(), "vertex 5 is not in 0..3");
        assert!(GraphError::SelfLoop { vertex: 2 }
            .to_string()
            .contains("2-2"));
    }

    #[test]
    fn representations_agree_on_a_random_script() {
        for directed in [false, true] {
            both(6, directed, |g| {
                let mut log = Vec::new();
                let mut x: usize = 7;
                for _ in 0..60 {
                    x = (x * 31 + 11) % 97;
                    let (u, v) = (x % 7, (x / 7) % 7); // 6 is out of range
                    let result = if x % 3 == 0 {
                        format!("{:?}", g.remove_edge(u, v))
                    } else {
                        format!("{:?}", g.add_edge(u, v))
                    };
                    log.push(result);
                }
                for u in 0..7 {
                    log.push(format!(
                        "{:?} {:?} {:?}",
                        g.neighbors(u),
                        g.degree(u),
                        g.in_degree(u)
                    ));
                }
                log.push(format!("{:?} {}", g.edges(), g.edge_count()));
                log
            });
        }
    }
}
