//! # Topological sort (DFS) demo
//!
//! A runnable tour of `topological_sort_dfs`: a vertex is finished after
//! everything it points to, so the reversed finishing order is a valid
//! order; on the same DAG as the Kahn demo (a different but valid order), a
//! graph with no edges, a cycle (the result is empty), and an edge to a
//! missing vertex, which returns an error.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example graphordering_topologicalsortdfs
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::graphordering::topologicalsortdfs::topological_sort_dfs;

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== Topological sort (DFS) ==");
    // Edge (u, v) means "u must come before v".
    let prerequisites = [(5, 2), (5, 0), (4, 0), (4, 1), (2, 3), (3, 1)];
    println!("edges -> {prerequisites:?}");
    let order = topological_sort_dfs(6, &prerequisites).expect("vertices are in 0..6");
    println!("topological_sort_dfs(6, edges) -> {order:?}");
    // Check the answer: every edge (u, v) must have u before v.
    let position = |x: usize| order.iter().position(|&y| y == x);
    let valid = prerequisites
        .iter()
        .all(|&(u, v)| position(u) < position(v));
    println!("every edge points forward -> {valid}");
    let none: [(usize, usize); 0] = [];
    println!(
        "topological_sort_dfs(3, []) -> {:?}",
        topological_sort_dfs(3, &none)
    );
    // Meeting a vertex that is still on the DFS stack means a cycle: empty result.
    println!(
        "topological_sort_dfs(2, [(0, 1), (1, 0)]) -> {:?}",
        topological_sort_dfs(2, &[(0, 1), (1, 0)])
    );
    match topological_sort_dfs(2, &[(0, 5)]) {
        Ok(order) => println!("topological_sort_dfs(2, [(0, 5)]) -> {order:?}"),
        Err(e) => println!("topological_sort_dfs(2, [(0, 5)]) -> error: {e}"),
    }
}
