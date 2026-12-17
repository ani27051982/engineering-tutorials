//! # Graph traversal
//!
//! Walk a graph vertex by vertex, one module per algorithm. All of them
//! take plain inputs (`n`, `edges`, and `directed` / `source` where they
//! matter); see [`crate::algorithms::graphutil`]. Edge weights are ignored
//! in this category.
//!
//! | Module | Function | Time | Space | Answers |
//! |---|---|---|---|---|
//! | [`bfs`] | `bfs` | O(V + E) | O(V) | visit order by distance in edges (uses the tutorial queue) |
//! | [`dfs`] | `dfs` | O(V + E) | O(V) | visit order deep first, recursive pre-order |
//! | [`cycledetection`] | `has_cycle` | O(V + E) | O(V + E) | is there a cycle (directed: colours; undirected: arrival edge) |
//! | [`connectedcomponents`] | `connected_components` | O(V + E) | O(V + E) | the connected pieces, normalised |
//! | [`bipartitecheck`] | `is_bipartite`, `bipartite_coloring` | O(V + E) | O(V + E) | can it be two-coloured, and how |
//!
//! Author: Animesh Kumar Dubey

pub mod bfs;
pub mod bipartitecheck;
pub mod connectedcomponents;
pub mod cycledetection;
pub mod dfs;
