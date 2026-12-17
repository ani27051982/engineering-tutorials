//! # Graph ordering
//!
//! Orders and groupings of the vertices of a **directed** graph, one module
//! per algorithm. Inputs are plain (`n`, `edges`; weights are ignored); see
//! [`crate::algorithms::graphutil`].
//!
//! | Module | Function | Time | Space | Answers |
//! |---|---|---|---|---|
//! | [`topologicalsortkahn`] | `topological_sort_kahn` | O(V + E) | O(V) | an order that respects every edge (empty on a cycle); FIFO queue of in-degree-0 vertices |
//! | [`topologicalsortdfs`] | `topological_sort_dfs` | O(V + E) | O(V) | the same question, answered by reversed DFS finishing order |
//! | [`kosaraju`] | `kosaraju` | O(V + E) | O(V + E) | strongly connected components, two DFS passes |
//! | [`tarjan`] | `tarjan` | O(V + E) | O(V) | strongly connected components, one DFS with low-links |
//!
//! Both SCC functions return components normalised (each sorted, ordered
//! by smallest vertex), so their outputs can be compared directly.
//!
//! Author: Animesh Kumar Dubey

pub mod kosaraju;
pub mod tarjan;
pub mod topologicalsortdfs;
pub mod topologicalsortkahn;
