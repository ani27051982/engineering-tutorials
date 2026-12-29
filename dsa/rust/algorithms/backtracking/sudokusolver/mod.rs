//! # Sudoku solver
//!
//! Fill a 9×9 grid so every row, column and 3×3 box holds 1..9 once.
//! Backtracking: put the smallest legal digit in the next empty cell, move
//! on, and undo when a later cell has no legal digit. Exponential in the
//! worst case, fast on real puzzles because each cell prunes most digits.
//!
//! Author: Animesh Kumar Dubey

use std::fmt;

/// A 9×9 grid; `0` means an empty cell.
pub type Grid = [[u8; 9]; 9];

/// Why [`sudoku_solve`] rejected a grid (checked in this order).
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum SudokuError {
    /// Not exactly 9 rows of 9 cells.
    WrongShape,
    /// A cell holds something other than 0..=9.
    ValueOutOfRange {
        /// Row of the cell.
        row: usize,
        /// Column of the cell.
        col: usize,
        /// The value found.
        value: i64,
    },
    /// Two givens already share a row, column or box.
    ClashingGivens {
        /// Row of the first given found in conflict.
        row: usize,
        /// Its column.
        col: usize,
    },
    /// The givens are consistent but no completion exists.
    NoSolution,
}

impl fmt::Display for SudokuError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::WrongShape => write!(f, "a sudoku grid needs 9 rows of 9 cells"),
            Self::ValueOutOfRange { row, col, value } => {
                write!(f, "cell ({row}, {col}) holds {value}, expected 0..=9")
            }
            Self::ClashingGivens { row, col } => {
                write!(f, "the given at ({row}, {col}) clashes with another given")
            }
            Self::NoSolution => write!(f, "the puzzle has no solution"),
        }
    }
}

impl std::error::Error for SudokuError {}

/// Checks the shape and values of a grid given as rows of integers (for
/// example parsed from JSON) and turns it into a [`Grid`].
///
/// O(1) (a grid has 81 cells).
///
/// # Errors
/// [`SudokuError::WrongShape`] or [`SudokuError::ValueOutOfRange`].
pub fn parse_grid(rows: &[Vec<i64>]) -> Result<Grid, SudokuError> {
    if rows.len() != 9 || rows.iter().any(|row| row.len() != 9) {
        return Err(SudokuError::WrongShape);
    }
    let mut grid = [[0u8; 9]; 9];
    for (r, row) in rows.iter().enumerate() {
        for (c, &value) in row.iter().enumerate() {
            grid[r][c] = u8::try_from(value).ok().filter(|v| *v <= 9).ok_or(
                SudokuError::ValueOutOfRange {
                    row: r,
                    col: c,
                    value,
                },
            )?;
        }
    }
    Ok(grid)
}

/// Solves a sudoku and returns the completed grid (the input is copied, not
/// changed).
///
/// 1. Reject givens that already clash (a `u8` grid can still hold 10..=255,
///    so values are checked too).
/// 2. List the empty cells in row-major order and fill them recursively:
///    try digits 1..9 ascending in the current cell; for each legal digit,
///    recurse into the next empty cell; if every digit fails, reset the cell
///    to 0 (forgetting this reset is a classic bug) and report failure so
///    the caller tries its next digit.
///
/// That fixed order means a grid with several solutions always returns the
/// same one, the first in that order. A digit is legal when it is not in
/// the cell's row, column or 3×3 box; the box starts at
/// `(3 * (row / 3), 3 * (col / 3))` with integer division.
///
/// Time: exponential in the number of empty cells in the worst case (9^k);
/// an easy puzzle needs a few thousand checks, a hard one hundreds of
/// thousands. Space: O(81).
///
/// # Errors
/// [`SudokuError::ValueOutOfRange`], [`SudokuError::ClashingGivens`] or
/// [`SudokuError::NoSolution`].
///
/// ```
/// use dsa::algorithms::backtracking::sudokusolver::sudoku_solve;
/// let mut puzzle = [[0u8; 9]; 9];
/// puzzle[0] = [5, 3, 0, 0, 7, 0, 0, 0, 0];
/// let solved = sudoku_solve(&puzzle).unwrap();
/// assert_eq!(solved[0][..2], [5, 3]);
/// assert!(solved.iter().all(|row| row.iter().all(|&d| (1..=9).contains(&d))));
/// ```
pub fn sudoku_solve(grid: &Grid) -> Result<Grid, SudokuError> {
    for (r, row) in grid.iter().enumerate() {
        if let Some((c, &value)) = row.iter().enumerate().find(|(_, &v)| v > 9) {
            return Err(SudokuError::ValueOutOfRange {
                row: r,
                col: c,
                value: i64::from(value),
            });
        }
    }
    let mut g = *grid;
    for r in 0..9 {
        for c in 0..9 {
            let value = g[r][c];
            if value != 0 {
                // Lift the given out so it does not clash with itself.
                g[r][c] = 0;
                if !is_legal(&g, r, c, value) {
                    return Err(SudokuError::ClashingGivens { row: r, col: c });
                }
                g[r][c] = value;
            }
        }
    }
    let empties: Vec<(usize, usize)> = (0..81)
        .map(|k| (k / 9, k % 9))
        .filter(|&(r, c)| g[r][c] == 0)
        .collect();
    if fill(&mut g, &empties) {
        Ok(g)
    } else {
        Err(SudokuError::NoSolution)
    }
}

/// Fills `empties[0]`, then the rest recursively. Returns `true` when every
/// cell is filled; on `false` the grid is back to how it was. Depth <= 81.
fn fill(g: &mut Grid, empties: &[(usize, usize)]) -> bool {
    let Some((&(r, c), rest)) = empties.split_first() else {
        return true;
    };
    for digit in 1..=9 {
        if is_legal(g, r, c, digit) {
            g[r][c] = digit;
            if fill(g, rest) {
                return true;
            }
        }
    }
    g[r][c] = 0;
    false
}

/// `true` if `digit` is not yet in row `r`, column `c` or their 3×3 box.
fn is_legal(g: &Grid, r: usize, c: usize, digit: u8) -> bool {
    let (box_row, box_col) = (3 * (r / 3), 3 * (c / 3));
    (0..9).all(|k| {
        g[r][k] != digit && g[k][c] != digit && g[box_row + k / 3][box_col + k % 3] != digit
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    const PUZZLE: Grid = [
        [5, 3, 0, 0, 7, 0, 0, 0, 0],
        [6, 0, 0, 1, 9, 5, 0, 0, 0],
        [0, 9, 8, 0, 0, 0, 0, 6, 0],
        [8, 0, 0, 0, 6, 0, 0, 0, 3],
        [4, 0, 0, 8, 0, 3, 0, 0, 1],
        [7, 0, 0, 0, 2, 0, 0, 0, 6],
        [0, 6, 0, 0, 0, 0, 2, 8, 0],
        [0, 0, 0, 4, 1, 9, 0, 0, 5],
        [0, 0, 0, 0, 8, 0, 0, 7, 9],
    ];

    fn is_complete_and_valid(g: &Grid) -> bool {
        let full = |cells: Vec<u8>| {
            let mut sorted = cells;
            sorted.sort_unstable();
            sorted == (1..=9).collect::<Vec<u8>>()
        };
        (0..9).all(|i| {
            full(g[i].to_vec())
                && full((0..9).map(|r| g[r][i]).collect())
                && full(
                    (0..9)
                        .map(|k| g[3 * (i / 3) + k / 3][3 * (i % 3) + k % 3])
                        .collect(),
                )
        })
    }

    #[test]
    fn solves_the_classic_puzzle_and_keeps_givens() {
        let solved = sudoku_solve(&PUZZLE).unwrap();
        assert!(is_complete_and_valid(&solved));
        for r in 0..9 {
            for c in 0..9 {
                if PUZZLE[r][c] != 0 {
                    assert_eq!(solved[r][c], PUZZLE[r][c]);
                }
            }
        }
        assert_eq!(solved[0], [5, 3, 4, 6, 7, 8, 9, 1, 2]);
    }

    #[test]
    fn empty_grid_gets_the_first_solution_in_search_order() {
        let solved = sudoku_solve(&[[0; 9]; 9]).unwrap();
        assert!(is_complete_and_valid(&solved));
        assert_eq!(solved[0], [1, 2, 3, 4, 5, 6, 7, 8, 9]);
    }

    #[test]
    fn solved_grid_is_returned_unchanged() {
        let solved = sudoku_solve(&PUZZLE).unwrap();
        assert_eq!(sudoku_solve(&solved), Ok(solved));
    }

    #[test]
    fn clashing_givens_are_rejected() {
        let mut grid = PUZZLE;
        grid[0][1] = 5; // same row as the 5 at (0, 0)
        assert_eq!(
            sudoku_solve(&grid),
            Err(SudokuError::ClashingGivens { row: 0, col: 0 })
        );
    }

    #[test]
    fn dead_cell_has_no_solution() {
        let mut grid = [[0u8; 9]; 9];
        grid[0] = [0, 1, 2, 3, 4, 5, 6, 7, 8];
        grid[4][0] = 9; // (0, 0) now has no legal digit
        assert_eq!(sudoku_solve(&grid), Err(SudokuError::NoSolution));
    }

    #[test]
    fn values_above_nine_are_rejected() {
        let mut grid = [[0u8; 9]; 9];
        grid[2][3] = 12;
        assert_eq!(
            sudoku_solve(&grid),
            Err(SudokuError::ValueOutOfRange {
                row: 2,
                col: 3,
                value: 12
            })
        );
    }

    #[test]
    fn parse_grid_checks_shape_then_values() {
        assert_eq!(
            parse_grid(&vec![vec![0; 9]; 8]),
            Err(SudokuError::WrongShape)
        );
        let mut ragged = vec![vec![0; 9]; 9];
        ragged[5].pop();
        assert_eq!(parse_grid(&ragged), Err(SudokuError::WrongShape));
        let mut bad = vec![vec![0; 9]; 9];
        bad[1][1] = -1;
        assert_eq!(
            parse_grid(&bad),
            Err(SudokuError::ValueOutOfRange {
                row: 1,
                col: 1,
                value: -1
            })
        );
        assert_eq!(parse_grid(&vec![vec![0; 9]; 9]), Ok([[0; 9]; 9]));
    }

    #[test]
    fn error_messages() {
        assert_eq!(
            SudokuError::NoSolution.to_string(),
            "the puzzle has no solution"
        );
    }
}
