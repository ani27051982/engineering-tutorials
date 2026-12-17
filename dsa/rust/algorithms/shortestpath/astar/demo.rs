//! # A* search demo
//!
//! A runnable tour of `astar_grid`: shortest path length on a text grid
//! (`.` open, `#` wall) guided by the Manhattan-distance estimate; a path
//! around walls, start equal to goal, a goal cut off by a wall, a goal on a
//! wall, and a grid with an unknown character, which returns an error.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example shortestpath_astar
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::shortestpath::astar::astar_grid;

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== A* search on a grid ==");
    let grid = ["....", ".##.", ".#..", "...."];
    for row in grid {
        println!("  {row}");
    }
    // f = g (moves so far) + h (Manhattan distance left) orders the frontier.
    println!(
        "astar_grid((0, 0) -> (2, 2)) -> {:?} moves",
        astar_grid(&grid, (0, 0), (2, 2))
    );
    println!(
        "astar_grid((3, 0) -> (0, 3)) -> {:?} moves",
        astar_grid(&grid, (3, 0), (0, 3))
    );
    println!(
        "astar_grid((1, 0) -> (1, 0)) -> {:?} moves (start is the goal)",
        astar_grid(&grid, (1, 0), (1, 0))
    );
    // A column of walls cuts the grid in two: no path is None, not an error.
    let split = [".#.", ".#.", ".#."];
    println!(
        "astar_grid({split:?}, (0, 0) -> (0, 2)) -> {:?}",
        astar_grid(&split, (0, 0), (0, 2))
    );
    println!(
        "astar_grid(grid, (0, 0) -> (1, 1)) -> {:?} (goal is a wall)",
        astar_grid(&grid, (0, 0), (1, 1))
    );
    match astar_grid(&["..", ".x"], (0, 0), (1, 1)) {
        Ok(moves) => println!("astar_grid([\"..\", \".x\"]) -> {moves:?}"),
        Err(e) => println!("astar_grid([\"..\", \".x\"]) -> error: {e}"),
    }
}
