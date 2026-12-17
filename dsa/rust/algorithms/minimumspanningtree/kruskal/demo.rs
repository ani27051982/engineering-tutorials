//! # Kruskal demo
//!
//! A runnable tour of `kruskal`: sort the edges by weight and keep each one
//! that joins two different components (tracked with union-find); on a
//! connected graph, a disconnected graph (a spanning forest), and an edge
//! to a missing vertex, which returns an error.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example minimumspanningtree_kruskal
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::minimumspanningtree::kruskal::kruskal;

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== Kruskal ==");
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
    let tree = kruskal(5, &edges).expect("all endpoints are in 0..5");
    // (1, 3, 8) is skipped: 1 and 3 are already joined through 0.
    println!("kruskal(5, edges) -> {tree:?}");
    println!(
        "total weight -> {}, edges kept -> {} (n - 1)",
        tree.iter().map(|e| e.2).sum::<i64>(),
        tree.len()
    );
    // Two components: the result is a spanning forest with n - 2 edges.
    println!(
        "kruskal(4, [(0, 1, 1), (2, 3, 1)]) -> {:?}",
        kruskal(4, &[(0, 1, 1), (2, 3, 1)])
    );
    println!(
        "kruskal(1, []) -> {:?} (one vertex, no edges)",
        kruskal(1, &[])
    );
    match kruskal(2, &[(0, 2, 1)]) {
        Ok(tree) => println!("kruskal(2, [(0, 2, 1)]) -> {tree:?}"),
        Err(e) => println!("kruskal(2, [(0, 2, 1)]) -> error: {e}"),
    }
}
