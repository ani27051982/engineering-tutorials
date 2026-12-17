//! # Connected components demo
//!
//! A runnable tour of `connected_components`: one BFS per unvisited vertex
//! groups an undirected graph into its components, each sorted and listed
//! by smallest vertex; with isolated vertices, a graph with no edges, and
//! an edge to a missing vertex, which returns an error.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example graphtraversal_connectedcomponents
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::graphtraversal::connectedcomponents::connected_components;

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== Connected components ==");
    let edges = [(5, 3), (4, 0), (0, 2), (1, 5)];
    // Every vertex not yet seen starts a new BFS, and that BFS finds its whole component.
    println!(
        "connected_components(6, {edges:?}) -> {:?}",
        connected_components(6, &edges)
    );
    // Vertices 6 and 7 have no edges: each is a component of its own.
    println!(
        "connected_components(8, {edges:?}) -> {:?}",
        connected_components(8, &edges)
    );
    let none: [(usize, usize); 0] = [];
    println!(
        "connected_components(3, []) -> {:?}",
        connected_components(3, &none)
    );
    println!(
        "connected_components(0, []) -> {:?} (empty graph)",
        connected_components(0, &none)
    );
    match connected_components(3, &[(0, 3)]) {
        Ok(groups) => println!("connected_components(3, [(0, 3)]) -> {groups:?}"),
        Err(e) => println!("connected_components(3, [(0, 3)]) -> error: {e}"),
    }
}
