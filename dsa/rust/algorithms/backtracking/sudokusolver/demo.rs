//! # Sudoku solver demo
//!
//! A runnable tour of the Sudoku lesson: `parse_grid` checks a 9x9 list of
//! numbers (0 = empty) and `sudoku_solve` fills it by trying 1..=9 in each
//! empty cell and backtracking on a clash; a classic puzzle, and three bad
//! inputs (wrong shape, clashing givens, out-of-range value), which return
//! errors.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example backtracking_sudokusolver
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::backtracking::sudokusolver::{parse_grid, sudoku_solve};

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== Sudoku solver ==");
    let rows: Vec<Vec<i64>> = vec![
        vec![5, 3, 0, 0, 7, 0, 0, 0, 0],
        vec![6, 0, 0, 1, 9, 5, 0, 0, 0],
        vec![0, 9, 8, 0, 0, 0, 0, 6, 0],
        vec![8, 0, 0, 0, 6, 0, 0, 0, 3],
        vec![4, 0, 0, 8, 0, 3, 0, 0, 1],
        vec![7, 0, 0, 0, 2, 0, 0, 0, 6],
        vec![0, 6, 0, 0, 0, 0, 2, 8, 0],
        vec![0, 0, 0, 4, 1, 9, 0, 0, 5],
        vec![0, 0, 0, 0, 8, 0, 0, 7, 9],
    ];
    let puzzle = parse_grid(&rows).expect("a valid 9x9 grid");
    match sudoku_solve(&puzzle) {
        Ok(solved) => {
            println!("sudoku_solve -> solved:");
            for row in solved {
                let line: Vec<String> = row.iter().map(u8::to_string).collect();
                println!("  {}", line.join(" "));
            }
        }
        Err(e) => println!("sudoku_solve -> error: {e}"),
    }
    // Error paths: a grid that is not 9x9, two 5s in one row, and a 10.
    match parse_grid(&rows[..8]) {
        Ok(_) => println!("parse_grid(8 rows) -> ok"),
        Err(e) => println!("parse_grid(8 rows) -> error: {e}"),
    }
    let mut clash = puzzle;
    clash[0][2] = 5;
    match sudoku_solve(&clash) {
        Ok(_) => println!("sudoku_solve(two 5s in row 0) -> solved"),
        Err(e) => println!("sudoku_solve(two 5s in row 0) -> error: {e}"),
    }
    let mut too_big = rows.clone();
    too_big[0][2] = 10;
    match parse_grid(&too_big) {
        Ok(_) => println!("parse_grid(a 10 in row 0) -> ok"),
        Err(e) => println!("parse_grid(a 10 in row 0) -> error: {e}"),
    }
}
