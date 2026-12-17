//! # Prim demo
//!
//! A runnable tour of `prim`: grow one tree from vertex 0, always adding
//! the cheapest edge that leaves it (taken from a min-heap); on the same
//! graph as the Kruskal demo (same total weight), a disconnected graph, and
//! an edge to a missing vertex, which returns an error.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example minimumspanningtree_prim
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::minimumspanningtree::prim::prim;

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== Prim ==");
    let edges = [
        (0, 1, 2),
        (0, 3, 6),
        (1, 2, 3),
        (1, 3, 8),
        (1, 4, 5),
        (2, 4, 7),
        (3, 4, 9),
    ];
    println!("edges (u, v, weight) -> {edges:?}");
    let tree = prim(5, &edges).expect("all endpoints are in 0..5");
    println!("prim(5, edges) -> {tree:?}");
    println!(
        "total weight -> {}, edges kept -> {}",
        tree.iter().map(|e| e.2).sum::<i64>(),
        tree.len()
    );
    // A disconnected graph: each component gets its own tree (a spanning forest).
    println!(
        "prim(4, [(0, 1, 1), (2, 3, 1)]) -> {:?}",
        prim(4, &[(0, 1, 1), (2, 3, 1)])
    );
    println!("prim(1, []) -> {:?} (one vertex, no edges)", prim(1, &[]));
    match prim(2, &[(0, 2, 1)]) {
        Ok(tree) => println!("prim(2, [(0, 2, 1)]) -> {tree:?}"),
        Err(e) => println!("prim(2, [(0, 2, 1)]) -> error: {e}"),
    }
}
