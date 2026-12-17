//! # Rat in a maze demo
//!
//! A runnable tour of `rat_in_maze`: every path from the top-left to the
//! bottom-right cell through open cells (1), moving D, L, R or U, marking
//! cells on the way in and unmarking them on the way out; a maze with two
//! paths, an open 3x3 grid, a blocked start, a 1x1 grid, and grids with bad
//! cells or ragged rows, which return errors.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example backtracking_ratinamaze
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::backtracking::ratinamaze::rat_in_maze;

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== Rat in a maze ==");
    let maze = vec![
        vec![1, 0, 0, 0],
        vec![1, 1, 0, 1],
        vec![1, 1, 0, 0],
        vec![0, 1, 1, 1],
    ];
    for row in &maze {
        println!("  {row:?}");
    }
    println!("rat_in_maze -> {:?}", rat_in_maze(&maze));
    // Unmarking on the way back lets later paths reuse cells: 12 paths here.
    let open = vec![vec![1; 3]; 3];
    println!(
        "rat_in_maze(open 3x3) -> {} paths",
        rat_in_maze(&open).map_or(0, |p| p.len())
    );
    println!(
        "rat_in_maze([[0, 1], [1, 1]]) -> {:?} (blocked start)",
        rat_in_maze(&[vec![0, 1], vec![1, 1]])
    );
    println!(
        "rat_in_maze([[1]]) -> {:?} (already there)",
        rat_in_maze(&[vec![1]])
    );
    match rat_in_maze(&[vec![1, 2], vec![1, 1]]) {
        Ok(paths) => println!("rat_in_maze([[1, 2], [1, 1]]) -> {paths:?}"),
        Err(e) => println!("rat_in_maze([[1, 2], [1, 1]]) -> error: {e}"),
    }
    match rat_in_maze(&[vec![1, 1], vec![1]]) {
        Ok(paths) => println!("rat_in_maze([[1, 1], [1]]) -> {paths:?}"),
        Err(e) => println!("rat_in_maze([[1, 1], [1]]) -> error: {e}"),
    }
}
