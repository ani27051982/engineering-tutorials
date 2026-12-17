//! # Bellman-Ford demo
//!
//! A runnable tour of `bellman_ford`: relax every edge n-1 times, which
//! handles negative weights that break Dijkstra; on a graph with a negative
//! edge, an unreachable vertex, and a negative cycle, which returns an
//! error.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example shortestpath_bellmanford
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::shortestpath::bellmanford::bellman_ford;

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== Bellman-Ford ==");
    // 1 -> 2 has weight -3, so 0 -> 1 -> 2 (4 - 3 = 1) beats 0 -> 2 (5).
    let edges = [(0, 1, 4), (0, 2, 5), (1, 2, -3), (2, 3, 2)];
    println!("edges (u, v, weight) -> {edges:?}");
    println!(
        "bellman_ford(5, edges, directed, 0) -> {:?}",
        bellman_ford(5, &edges, true, 0)
    );
    println!(
        "bellman_ford(5, edges, directed, 2) -> {:?}",
        bellman_ford(5, &edges, true, 2)
    );
    // Error path: a cycle with negative total weight has no shortest path,
    // detected because an n-th round of relaxation still improves something.
    let negative_cycle = [(0, 1, 1), (1, 2, -1), (2, 1, -1)];
    match bellman_ford(3, &negative_cycle, true, 0) {
        Ok(dist) => println!("bellman_ford(3, {negative_cycle:?}, directed, 0) -> {dist:?}"),
        Err(e) => println!("bellman_ford(3, {negative_cycle:?}, directed, 0) -> error: {e}"),
    }
}
