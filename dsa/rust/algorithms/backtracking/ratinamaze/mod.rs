//! # Rat in a maze
//!
//! List every path from the top-left to the bottom-right cell of a 0/1
//! grid, moving up, down, left or right through open cells (1) and never
//! visiting a cell twice. Backtracking marks a cell on entry and unmarks it
//! on exit. O(4^(rows·cols)) in the worst case.
//!
//! Author: Animesh Kumar Dubey

use std::fmt;

/// Why [`rat_in_maze`] rejected a grid.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum MazeError {
    /// No rows, or an empty first row.
    Empty,
    /// Row `row` does not have as many cells as row 0.
    Ragged {
        /// The first row whose length differs.
        row: usize,
    },
    /// A cell is neither 0 (wall) nor 1 (open).
    BadCell {
        /// Row of the cell.
        row: usize,
        /// Column of the cell.
        col: usize,
        /// The value found.
        value: i64,
    },
}

impl fmt::Display for MazeError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::Empty => write!(f, "the maze has no cells"),
            Self::Ragged { row } => write!(f, "row {row} has a different length than row 0"),
            Self::BadCell { row, col, value } => {
                write!(f, "cell ({row}, {col}) is {value}, expected 0 or 1")
            }
        }
    }
}

impl std::error::Error for MazeError {}

/// The moves in the order they are tried. D, L, R, U is alphabetical, so
/// the paths come out sorted.
const MOVES: [(char, isize, isize); 4] = [('D', 1, 0), ('L', 0, -1), ('R', 0, 1), ('U', -1, 0)];

/// Every simple path from `(0, 0)` to `(rows-1, cols-1)` through cells equal
/// to 1, as strings of moves `D` (row+1), `L` (col-1), `R` (col+1) and `U`
/// (row-1), sorted ascending. Grids may be rectangular.
///
/// From the current cell, try D, L, R, U in that order; step into a cell
/// that is inside the grid, open and not already on the path. **Mark** the
/// cell on entry and **unmark** it when returning, so other paths may use it
/// (never unmarking loses paths: an open 3×3 grid has 12). All four
/// directions are needed: some mazes can only be solved by going up or
/// left for a while.
///
/// A blocked start or end gives no path (`[]`); an open 1×1 grid gives one
/// empty path (`[""]`).
///
/// O(4^(rows·cols)) time in the worst case, O(rows·cols) extra space.
///
/// # Errors
/// [`MazeError`] for an empty grid, ragged rows or a value other than 0/1.
///
/// ```
/// use dsa::algorithms::backtracking::ratinamaze::rat_in_maze;
/// let maze = vec![
///     vec![1, 0, 0, 0],
///     vec![1, 1, 0, 1],
///     vec![1, 1, 0, 0],
///     vec![0, 1, 1, 1],
/// ];
/// assert_eq!(rat_in_maze(&maze).unwrap(), ["DDRDRR", "DRDDRR"]);
/// ```
pub fn rat_in_maze(grid: &[Vec<i64>]) -> Result<Vec<String>, MazeError> {
    let cols = grid.first().map_or(0, Vec::len);
    if cols == 0 {
        return Err(MazeError::Empty);
    }
    for (r, row) in grid.iter().enumerate() {
        if row.len() != cols {
            return Err(MazeError::Ragged { row: r });
        }
        if let Some((c, &value)) = row.iter().enumerate().find(|(_, &v)| v != 0 && v != 1) {
            return Err(MazeError::BadCell {
                row: r,
                col: c,
                value,
            });
        }
    }
    let rows = grid.len();
    let mut paths = Vec::new();
    if grid[0][0] == 1 && grid[rows - 1][cols - 1] == 1 {
        let mut maze = Maze {
            grid,
            visited: vec![vec![false; cols]; rows],
            path: String::new(),
            paths: &mut paths,
        };
        maze.walk(0, 0);
    }
    // Already sorted thanks to the D, L, R, U order; sorting documents and
    // guarantees the contract.
    paths.sort();
    Ok(paths)
}

/// The search state shared by the recursive calls.
struct Maze<'a> {
    grid: &'a [Vec<i64>],
    visited: Vec<Vec<bool>>,
    path: String,
    paths: &'a mut Vec<String>,
}

impl Maze<'_> {
    /// Explores from `(r, c)`, which is open and not yet visited.
    /// Recursion depth is at most rows·cols.
    fn walk(&mut self, r: usize, c: usize) {
        let (rows, cols) = (self.grid.len(), self.grid[0].len());
        if (r, c) == (rows - 1, cols - 1) {
            self.paths.push(self.path.clone());
            return;
        }
        self.visited[r][c] = true;
        for (letter, dr, dc) in MOVES {
            let (Some(nr), Some(nc)) = (r.checked_add_signed(dr), c.checked_add_signed(dc)) else {
                continue; // stepped off the top or left edge
            };
            if nr < rows && nc < cols && self.grid[nr][nc] == 1 && !self.visited[nr][nc] {
                self.path.push(letter);
                self.walk(nr, nc);
                self.path.pop();
            }
        }
        // Unmark so that other paths may pass through this cell.
        self.visited[r][c] = false;
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn classic_maze() {
        let maze = vec![
            vec![1, 0, 0, 0],
            vec![1, 1, 0, 1],
            vec![1, 1, 0, 0],
            vec![0, 1, 1, 1],
        ];
        assert_eq!(rat_in_maze(&maze).unwrap(), ["DDRDRR", "DRDDRR"]);
    }

    #[test]
    fn single_open_cell_has_one_empty_path() {
        assert_eq!(rat_in_maze(&[vec![1]]).unwrap(), [""]);
        assert!(rat_in_maze(&[vec![0]]).unwrap().is_empty());
    }

    #[test]
    fn blocked_start_or_end() {
        assert!(rat_in_maze(&[vec![0, 1], vec![1, 1]]).unwrap().is_empty());
        assert!(rat_in_maze(&[vec![1, 1], vec![1, 0]]).unwrap().is_empty());
    }

    #[test]
    fn open_3x3_has_12_paths() {
        assert_eq!(rat_in_maze(&vec![vec![1; 3]; 3]).unwrap().len(), 12);
    }

    #[test]
    fn needs_up_and_left_moves() {
        let maze = vec![
            vec![1, 1, 1],
            vec![0, 0, 1],
            vec![1, 1, 1],
            vec![1, 0, 0],
            vec![1, 1, 1],
        ];
        assert_eq!(rat_in_maze(&maze).unwrap(), ["RRDDLLDDRR"]);
        let up = vec![vec![1, 0, 1, 1], vec![1, 1, 1, 1]];
        assert_eq!(rat_in_maze(&up).unwrap(), ["DRRR", "DRRURD"]);
    }

    #[test]
    fn errors() {
        assert_eq!(rat_in_maze(&[]), Err(MazeError::Empty));
        assert_eq!(rat_in_maze(&[vec![]]), Err(MazeError::Empty));
        assert_eq!(
            rat_in_maze(&[vec![1, 1], vec![1]]),
            Err(MazeError::Ragged { row: 1 })
        );
        assert_eq!(
            rat_in_maze(&[vec![1, 2], vec![1, 1]]),
            Err(MazeError::BadCell {
                row: 0,
                col: 1,
                value: 2
            })
        );
        assert_eq!(MazeError::Empty.to_string(), "the maze has no cells");
    }
}
