//! # Graph ordering
//!
//! Orders and groupings of the vertices of a directed graph, one module per
//! algorithm. Inputs are plain (`n`, `edges`); see
//! [`crate::algorithms::graphutil`].
//!
//! | Module | Function | Time | Space | Answers |
//! |---|---|---|---|---|
//! | [`topologicalsortkahn`] | `topological_sort_kahn` | O(V + E) | O(V) | an order that respects every edge (empty on a cycle) |

pub mod topologicalsortkahn;
