//! # Cycle detection demo
//!
//! A runnable tour of `has_cycle`: three-colour DFS for directed graphs and
//! parent-aware DFS for undirected ones, on the same diamond read both
//! ways, a directed back edge, parallel edges, a self-loop, a forest, and
//! an edge to a missing vertex, which returns an error.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example graphtraversal_cycledetection
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::graphtraversal::cycledetection::has_cycle;

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== Cycle detection ==");
    let diamond = [(0, 1), (0, 2), (1, 3), (2, 3)];
    // Directed: 0 -> 1 -> 3 and 0 -> 2 -> 3 never lead back to 0.
    println!(
        "has_cycle(4, {diamond:?}, directed) -> {:?}",
        has_cycle(4, &diamond, true)
    );
    // Undirected: the same edges form the loop 0-1-3-2-0.
    println!(
        "has_cycle(4, {diamond:?}, undirected) -> {:?}",
        has_cycle(4, &diamond, false)
    );
    // A back edge to a vertex still on the DFS stack ("grey") is a directed cycle.
    println!(
        "has_cycle(3, [(0, 1), (1, 2), (2, 0)], directed) -> {:?}",
        has_cycle(3, &[(0, 1), (1, 2), (2, 0)], true)
    );
    // Undirected: going back along the edge you came in on is not a cycle,
    // but a second, parallel edge between the same two vertices is.
    println!(
        "has_cycle(2, [(0, 1)], undirected) -> {:?}",
        has_cycle(2, &[(0, 1)], false)
    );
    println!(
        "has_cycle(2, [(0, 1), (0, 1)], undirected) -> {:?}",
        has_cycle(2, &[(0, 1), (0, 1)], false)
    );
    println!(
        "has_cycle(1, [(0, 0)], directed) -> {:?} (self-loop)",
        has_cycle(1, &[(0, 0)], true)
    );
    println!(
        "has_cycle(5, [(0, 1), (2, 3)], undirected) -> {:?} (a forest)",
        has_cycle(5, &[(0, 1), (2, 3)], false)
    );
    match has_cycle(2, &[(0, 4)], true) {
        Ok(found) => println!("has_cycle(2, [(0, 4)], directed) -> {found}"),
        Err(e) => println!("has_cycle(2, [(0, 4)], directed) -> error: {e}"),
    }
}
