//! # Dijkstra demo
//!
//! A runnable tour of `dijkstra`: shortest distances from one source with
//! non-negative weights, using a min-heap; on a small directed graph where
//! the direct edge is not the shortest, the same edges undirected, an
//! unreachable vertex, and a source out of range, which returns an error.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example shortestpath_dijkstra
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::shortestpath::dijkstra::dijkstra;

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== Dijkstra ==");
    // 0 -> 1 costs 4 directly, but 0 -> 2 -> 1 costs 1 + 2 = 3.
    let edges: [(usize, usize, u64); 4] = [(0, 1, 4), (0, 2, 1), (2, 1, 2), (1, 3, 5)];
    println!("edges (u, v, weight) -> {edges:?}");
    println!(
        "dijkstra(5, edges, directed, 0) -> {:?}",
        dijkstra(5, &edges, true, 0)
    );
    // Vertex 4 has no edges: its distance is None, not infinity or -1.
    println!(
        "dijkstra(5, edges, undirected, 3) -> {:?}",
        dijkstra(5, &edges, false, 3)
    );
    // Directed edges only lead forward: from 3 nothing else is reachable.
    println!(
        "dijkstra(5, edges, directed, 3) -> {:?}",
        dijkstra(5, &edges, true, 3)
    );
    match dijkstra(5, &edges, true, 7) {
        Ok(dist) => println!("dijkstra(5, edges, directed, 7) -> {dist:?}"),
        Err(e) => println!("dijkstra(5, edges, directed, 7) -> error: {e}"),
    }
}
