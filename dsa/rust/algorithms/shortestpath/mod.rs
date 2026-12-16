//! # Shortest paths
//!
//! Smallest total edge weight from a source to every vertex, one module per
//! algorithm. Inputs are plain (`n`, `edges`, `directed`, `source`); see
//! [`crate::algorithms::graphutil`].
//!
//! | Module | Function | Time | Space | Weights |
//! |---|---|---|---|---|
//! | [`dijkstra`] | `dijkstra` | O((V + E) log V) | O(V + E) | non-negative |

pub mod dijkstra;
