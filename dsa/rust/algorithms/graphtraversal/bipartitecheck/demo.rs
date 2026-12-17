//! # Bipartite check demo
//!
//! A runnable tour of `is_bipartite` and `bipartite_coloring`: BFS
//! two-colouring, where an edge between two vertices of the same colour
//! proves an odd cycle; on an even cycle, an odd cycle, the complete
//! bipartite graph K2,3, a self-loop, a disconnected graph, and an edge to
//! a missing vertex, which returns an error.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example graphtraversal_bipartitecheck
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::graphtraversal::bipartitecheck::{bipartite_coloring, is_bipartite};

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== Bipartite check ==");
    let square = [(0, 1), (1, 2), (2, 3), (3, 0)];
    let triangle = [(0, 1), (1, 2), (2, 0)];
    println!(
        "is_bipartite(4, square) -> {:?} (even cycle)",
        is_bipartite(4, &square)
    );
    // An odd cycle forces two neighbours to share a colour.
    println!(
        "is_bipartite(3, triangle) -> {:?} (odd cycle)",
        is_bipartite(3, &triangle)
    );
    let k23 = [(0, 2), (0, 3), (0, 4), (1, 2), (1, 3), (1, 4)];
    println!(
        "bipartite_coloring(5, K2,3) -> {:?}",
        bipartite_coloring(5, &k23)
    );
    println!(
        "bipartite_coloring(2, [(0, 0)]) -> {:?} (a self-loop)",
        bipartite_coloring(2, &[(0, 0)])
    );
    // Each component is coloured on its own, starting from colour 0.
    println!(
        "bipartite_coloring(4, [(0, 1), (2, 3)]) -> {:?}",
        bipartite_coloring(4, &[(0, 1), (2, 3)])
    );
    match is_bipartite(2, &[(0, 2)]) {
        Ok(answer) => println!("is_bipartite(2, [(0, 2)]) -> {answer}"),
        Err(e) => println!("is_bipartite(2, [(0, 2)]) -> error: {e}"),
    }
}
