//! # Minimum spanning tree
//!
//! Connect every vertex of a weighted **undirected** graph with the
//! smallest total edge weight, one module per algorithm. Both lessons take
//! plain inputs, `n` and signed edges `(u, v, w)` (`w: i64`, negative
//! weights allowed), and return the minimum spanning **forest** (one tree
//! per connected component) as a list of chosen edges.
//!
//! | Module | Function | Time | Space | Idea |
//! |---|---|---|---|---|
//! | [`kruskal`] | `kruskal` | O(E log E) | O(V + E) | cheapest edges first, union-find rejects cycles |
//! | [`prim`] | `prim` | O(E log E) | O(V + E) | grow one tree, cheapest leaving edge from a min-heap |
//!
//! Both rely on the **cut property**: for any split of the vertices into
//! two groups, a cheapest edge crossing the split is in some minimum
//! spanning tree. They return the same total weight; when several MSTs
//! exist they may pick different edges.
//!
//! Author: Animesh Kumar Dubey

pub mod kruskal;
pub mod prim;
