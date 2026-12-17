//! # Graph demo
//!
//! A runnable tour of the [`Graph`] trait through its two representations,
//! [`AdjacencyListGraph`] and [`AdjacencyMatrixGraph`]: the same script runs
//! on both (undirected), then a directed list shows in- and out-degrees.
//! Self-loops and out-of-range vertices are rejected with errors.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example graph
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::datastructures::graph::adjacencylist::AdjacencyListGraph;
use dsa::datastructures::graph::adjacencymatrix::AdjacencyMatrixGraph;
use dsa::datastructures::graph::Graph;

/// Runs one script against any `Graph`, so both representations are seen
/// to behave the same way through the trait.
fn script(name: &str, g: &mut dyn Graph) {
    println!("== {name} (undirected, 4 vertices) ==");
    for (u, v) in [(0, 1), (1, 2), (2, 0), (2, 3)] {
        g.add_edge(u, v).expect("valid, distinct vertices");
    }
    println!(
        "add_edge (0,1), (1,2), (2,0), (2,3) -> edge_count {}",
        g.edge_count()
    );
    println!("edges -> {:?}", g.edges());
    // Undirected: (1, 0) is the same edge as (0, 1).
    println!("add_edge(1, 0) -> {:?} (already there)", g.add_edge(1, 0));
    println!("has_edge(3, 2) -> {:?}", g.has_edge(3, 2));
    println!(
        "neighbors(2) -> {:?}, degree(2) -> {:?}",
        g.neighbors(2),
        g.degree(2)
    );
    println!(
        "remove_edge(0, 2) -> {:?}, edges {:?}",
        g.remove_edge(0, 2),
        g.edges()
    );
    match g.add_edge(1, 1) {
        Ok(added) => println!("add_edge(1, 1) -> {added}"),
        Err(e) => println!("add_edge(1, 1) -> error: {e}"),
    }
    match g.neighbors(9) {
        Ok(n) => println!("neighbors(9) -> {n:?}"),
        Err(e) => println!("neighbors(9) -> error: {e}"),
    }
    println!();
}

/// Exercises both representations, then a directed graph.
fn main() {
    script("Adjacency list", &mut AdjacencyListGraph::new(4, false));
    script("Adjacency matrix", &mut AdjacencyMatrixGraph::new(4, false));

    println!("== Directed adjacency list ==");
    let mut g = AdjacencyListGraph::new(3, true);
    for (u, v) in [(0, 2), (0, 1), (1, 2)] {
        g.add_edge(u, v).expect("valid edge");
    }
    // Neighbours come back sorted, whatever the insertion order.
    println!(
        "add_edge (0,2), (0,1), (1,2) -> neighbors(0) {:?}",
        g.neighbors(0)
    );
    println!(
        "degree(0) (out) -> {:?}, in_degree(2) -> {:?}",
        g.degree(0),
        g.in_degree(2)
    );
    println!(
        "has_edge(2, 0) -> {:?} (direction matters)",
        g.has_edge(2, 0)
    );
}
