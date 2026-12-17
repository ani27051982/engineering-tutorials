//! # Backtracking
//!
//! Build a solution one choice at a time and undo the last choice as soon
//! as it cannot lead to a valid answer. Every lesson here has the same
//! shape: *choose* (mark), *explore* (recurse), *unchoose* (unmark), and
//! the order in which choices are tried fixes the order of the output.
//!
//! | Module | Function | Time |
//! |---|---|---|
//! | [`nqueens`] | `n_queens_solutions`, `n_queens_count` | O(n!) |
//! | [`sudokusolver`] | `sudoku_solve`, `parse_grid` | exponential worst case, fast in practice |
//! | [`permutations`] | `permutations` | O(n · n!) |
//! | [`subsets`] | `subsets` | O(n · 2ⁿ) |
//! | [`ratinamaze`] | `rat_in_maze` | O(4^(rows·cols)) worst case |
//!
//! Author: Animesh Kumar Dubey

pub mod nqueens;
pub mod permutations;
pub mod ratinamaze;
pub mod subsets;
pub mod sudokusolver;
