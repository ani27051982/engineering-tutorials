//! # Graph traversal
//!
//! Visit every vertex reachable from a source, one module per algorithm.
//! All of them take plain inputs (`n`, `edges`, `directed`, `source`); see
//! [`crate::algorithms::graphutil`].
//!
//! | Module | Function | Time | Space | Visit order |
//! |---|---|---|---|---|
//! | [`bfs`] | `bfs` | O(V + E) | O(V) | by distance in edges (uses the tutorial queue) |
//! | [`dfs`] | `dfs` | O(V + E) | O(V) | deep first, recursive pre-order |

pub mod bfs;
pub mod dfs;
