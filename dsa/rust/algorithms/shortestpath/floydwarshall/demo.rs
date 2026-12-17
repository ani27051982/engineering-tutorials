//! # Floyd-Warshall demo
//!
//! A runnable tour of `floyd_warshall`: all-pairs shortest distances by
//! allowing intermediate vertices 0, 1, 2, ... one at a time; on a small
//! directed graph (row by row), the same edges undirected, and a negative
//! cycle, which returns an error.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example shortestpath_floydwarshall
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::shortestpath::floydwarshall::floyd_warshall;

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== Floyd-Warshall ==");
    let edges = [(0, 1, 5), (0, 3, 10), (1, 2, 3), (2, 3, 1)];
    println!("edges (u, v, weight) -> {edges:?}");
    // Row i is the distance from i to every vertex; None means unreachable.
    let directed = floyd_warshall(4, &edges, true).expect("no negative cycle");
    for (i, row) in directed.iter().enumerate() {
        println!("directed, from {i} -> {row:?}");
    }
    // 0 -> 3 costs 10 directly but 5 + 3 + 1 = 9 through 1 and 2.
    let undirected = floyd_warshall(4, &edges, false).expect("no negative cycle");
    println!("undirected, from 3 -> {:?}", undirected[3]);
    match floyd_warshall(2, &[(0, 1, 2), (1, 0, -3)], true) {
        Ok(dist) => println!("floyd_warshall(2, [(0, 1, 2), (1, 0, -3)], directed) -> {dist:?}"),
        Err(e) => println!("floyd_warshall(2, [(0, 1, 2), (1, 0, -3)], directed) -> error: {e}"),
    }
}
