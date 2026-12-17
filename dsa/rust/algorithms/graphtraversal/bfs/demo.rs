//! # Breadth-first search demo
//!
//! A runnable tour of `bfs`: visit vertices level by level from a source
//! using a queue, on an undirected tree, a directed graph (direction limits
//! what is reachable), a disconnected vertex, and a source out of range,
//! which returns an error.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example graphtraversal_bfs
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::graphtraversal::bfs::bfs;

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== Breadth-first search ==");
    // 0 - 1 - 3
    // |   |
    // 2   4
    // |
    // 5
    let edges = [(0, 1), (0, 2), (1, 3), (1, 4), (2, 5)];
    println!("edges -> {edges:?}");
    // Level 0: 0; level 1: 1, 2; level 2: 3, 4, 5.
    println!(
        "bfs(6, edges, undirected, 0) -> {:?}",
        bfs(6, &edges, false, 0)
    );
    println!(
        "bfs(6, edges, undirected, 3) -> {:?}",
        bfs(6, &edges, false, 3)
    );
    // Directed: from 3 there is no edge out, so only 3 is visited.
    println!(
        "bfs(6, edges, directed, 3) -> {:?}",
        bfs(6, &edges, true, 3)
    );
    // Edge case: vertex 6 has no edges at all.
    println!(
        "bfs(7, edges, undirected, 6) -> {:?}",
        bfs(7, &edges, false, 6)
    );
    // Error path: there is no vertex 9 in a 6-vertex graph.
    match bfs(6, &edges, false, 9) {
        Ok(order) => println!("bfs(6, edges, undirected, 9) -> {order:?}"),
        Err(e) => println!("bfs(6, edges, undirected, 9) -> error: {e}"),
    }
}
