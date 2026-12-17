//! # Shortest paths
//!
//! Smallest total edge weight from a source to every vertex (or between
//! all pairs, or across a grid), one module per algorithm. Graph inputs are
//! plain (`n`, `edges`, `directed`, `source`); see
//! [`crate::algorithms::graphutil`]. Dijkstra takes `u64` weights, so a
//! negative weight cannot even be passed; Bellman-Ford and Floyd-Warshall
//! take signed `(u, v, w)` edges with `w: i64`.
//!
//! | Module | Function | Time | Space | Weights | Unreachable |
//! |---|---|---|---|---|---|
//! | [`dijkstra`] | `dijkstra` | O((V + E) log V) | O(V + E) | non-negative | `None` |
//! | [`bellmanford`] | `bellman_ford` | O(V · E) | O(V + E) | any; reachable negative cycle → error | `None` |
//! | [`floydwarshall`] | `floyd_warshall` | O(V³) | O(V²) | any; any negative cycle → error | `None` |
//! | [`astar`] | `astar_grid` | O(RC log RC) | O(RC) | unit moves on a grid | `None` |
//!
//! [`error`] holds [`error::ShortestPathError`], used by the lessons that
//! can meet a negative cycle or an invalid grid.
//!
//! Author: Animesh Kumar Dubey

pub mod astar;
pub mod bellmanford;
pub mod dijkstra;
pub mod error;
pub mod floydwarshall;
