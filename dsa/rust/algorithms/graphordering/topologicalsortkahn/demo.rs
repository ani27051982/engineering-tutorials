//! # Topological sort (Kahn's algorithm) demo
//!
//! A runnable tour of `topological_sort_kahn`: repeatedly take a vertex
//! with no remaining incoming edges (in-degree 0) from a queue; on a small
//! DAG, a graph with no edges, a cycle (the result is empty), and an edge
//! to a missing vertex, which returns an error.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example graphordering_topologicalsortkahn
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::graphordering::topologicalsortkahn::topological_sort_kahn;

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== Topological sort (Kahn) ==");
    // Edge (u, v) means "u must come before v".
    let prerequisites = [(5, 2), (5, 0), (4, 0), (4, 1), (2, 3), (3, 1)];
    println!("edges -> {prerequisites:?}");
    // 4 and 5 start with in-degree 0; removing them frees 2 and 0, and so on.
    println!(
        "topological_sort_kahn(6, edges) -> {:?}",
        topological_sort_kahn(6, &prerequisites)
    );
    let none: [(usize, usize); 0] = [];
    println!(
        "topological_sort_kahn(3, []) -> {:?} (no constraints)",
        topological_sort_kahn(3, &none)
    );
    // A cycle never reaches in-degree 0, so no order exists: the result is empty.
    println!(
        "topological_sort_kahn(2, [(0, 1), (1, 0)]) -> {:?}",
        topological_sort_kahn(2, &[(0, 1), (1, 0)])
    );
    match topological_sort_kahn(2, &[(0, 5)]) {
        Ok(order) => println!("topological_sort_kahn(2, [(0, 5)]) -> {order:?}"),
        Err(e) => println!("topological_sort_kahn(2, [(0, 5)]) -> error: {e}"),
    }
}
