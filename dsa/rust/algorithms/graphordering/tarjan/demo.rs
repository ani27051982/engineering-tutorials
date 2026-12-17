//! # Tarjan's algorithm demo
//!
//! A runnable tour of `tarjan`: strongly connected components in one DFS,
//! using discovery indexes and low-links; on the same linked cycles as the
//! Kosaraju demo (same components), a smaller example, a DAG, and an edge
//! to a missing vertex, which returns an error.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example graphordering_tarjan
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::graphordering::tarjan::tarjan;

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== Tarjan (strongly connected components) ==");
    // Three cycles 0-1-2, 3-4-5 and 6-7, linked by one-way edges.
    let edges = [
        (0, 1),
        (1, 2),
        (2, 0),
        (2, 3),
        (3, 4),
        (4, 5),
        (5, 3),
        (6, 5),
        (6, 7),
        (7, 6),
    ];
    println!("edges -> {edges:?}");
    // A vertex whose low-link equals its own index is the root of a component.
    println!("tarjan(8, edges) -> {:?}", tarjan(8, &edges));
    println!(
        "tarjan(5, [(4, 2), (2, 4), (1, 3), (3, 1), (0, 4)]) -> {:?}",
        tarjan(5, &[(4, 2), (2, 4), (1, 3), (3, 1), (0, 4)])
    );
    println!(
        "tarjan(3, [(0, 1), (1, 2)]) -> {:?} (a DAG)",
        tarjan(3, &[(0, 1), (1, 2)])
    );
    match tarjan(2, &[(0, 3)]) {
        Ok(sccs) => println!("tarjan(2, [(0, 3)]) -> {sccs:?}"),
        Err(e) => println!("tarjan(2, [(0, 3)]) -> error: {e}"),
    }
}
