//! # Kosaraju's algorithm demo
//!
//! A runnable tour of `kosaraju`: strongly connected components from two
//! DFS passes, the second on the reversed graph in reverse finishing order;
//! on three linked cycles, a DAG (every vertex alone), and an edge to a
//! missing vertex, which returns an error.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example graphordering_kosaraju
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::graphordering::kosaraju::kosaraju;

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== Kosaraju (strongly connected components) ==");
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
    println!("kosaraju(8, edges) -> {:?}", kosaraju(8, &edges));
    // In a DAG nobody can get back to where they started: n singleton components.
    println!(
        "kosaraju(3, [(0, 1), (1, 2)]) -> {:?}",
        kosaraju(3, &[(0, 1), (1, 2)])
    );
    println!(
        "kosaraju(2, [(0, 1), (1, 0)]) -> {:?}",
        kosaraju(2, &[(0, 1), (1, 0)])
    );
    match kosaraju(2, &[(0, 3)]) {
        Ok(sccs) => println!("kosaraju(2, [(0, 3)]) -> {sccs:?}"),
        Err(e) => println!("kosaraju(2, [(0, 3)]) -> error: {e}"),
    }
}
