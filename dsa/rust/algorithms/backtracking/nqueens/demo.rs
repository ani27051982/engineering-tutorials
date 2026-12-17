//! # N-Queens demo
//!
//! A runnable tour of the N-Queens lesson: `n_queens_solutions` places one
//! queen per row, backtracking when a column or diagonal is attacked, and
//! `n_queens_count` counts the solutions; the two 4x4 boards drawn out,
//! counts for n = 1..=8, and n = 2 and 3, which have no solution.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example backtracking_nqueens
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::backtracking::nqueens::{n_queens_count, n_queens_solutions};

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== N-Queens ==");
    // Each solution lists the queen's column for row 0, 1, 2, ...
    let solutions = n_queens_solutions(4);
    println!("n_queens_solutions(4) -> {solutions:?}");
    for columns in &solutions {
        for &col in columns {
            let row: String = (0..4).map(|c| if c == col { 'Q' } else { '.' }).collect();
            println!("  {row}");
        }
        println!();
    }
    let counts: Vec<usize> = (1..=8).map(n_queens_count).collect();
    println!("n_queens_count(1..=8) -> {counts:?}");
    // Edge cases: no solution is an empty list, not an error.
    println!(
        "n_queens_solutions(2) -> {:?}, n_queens_solutions(3) -> {:?}",
        n_queens_solutions(2),
        n_queens_solutions(3)
    );
    println!(
        "n_queens_solutions(0) -> {:?} (one empty board)",
        n_queens_solutions(0)
    );
}
