//! # Depth-first search demo
//!
//! A runnable tour of `dfs`: follow one branch as deep as possible before
//! backtracking, on an undirected tree (compare the order with BFS), a
//! directed graph, a cycle (visited vertices are not revisited), and a
//! source out of range, which returns an error.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example graphtraversal_dfs
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::graphtraversal::dfs::dfs;

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== Depth-first search ==");
    // 0 - 1 - 3
    // |   |
    // 2   4
    // |
    // 5
    let edges = [(0, 1), (0, 2), (1, 3), (1, 4), (2, 5)];
    println!("edges -> {edges:?}");
    // The whole 0-1 branch (3, 4) is finished before 2 is visited; BFS gives 0, 1, 2, 3, 4, 5.
    println!(
        "dfs(6, edges, undirected, 0) -> {:?}",
        dfs(6, &edges, false, 0)
    );
    println!(
        "dfs(6, edges, directed, 1) -> {:?}",
        dfs(6, &edges, true, 1)
    );
    // A cycle: the visited set stops the walk from going round forever.
    let cycle = [(0, 1), (1, 2), (2, 0)];
    println!(
        "dfs(3, {cycle:?}, directed, 0) -> {:?}",
        dfs(3, &cycle, true, 0)
    );
    // Error path: an edge endpoint outside 0..n.
    match dfs(3, &[(0, 1), (1, 5)], false, 0) {
        Ok(order) => println!("dfs(3, [(0, 1), (1, 5)], undirected, 0) -> {order:?}"),
        Err(e) => println!("dfs(3, [(0, 1), (1, 5)], undirected, 0) -> error: {e}"),
    }
}
