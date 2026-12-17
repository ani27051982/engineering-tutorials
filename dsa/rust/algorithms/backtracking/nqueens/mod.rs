//! # N-Queens
//!
//! Place `n` queens on an `n × n` board so that no two attack each other
//! (same row, column or diagonal). Backtracking places one queen per row
//! and undoes a placement as soon as the next row has no safe column.
//! O(n!) worst case; three boolean arrays make each safety check O(1).
//!
//! Author: Animesh Kumar Dubey

/// Every solution for an `n × n` board, each as the queen's **column for
/// every row** (row 0 first, columns 0-based), sorted lexicographically.
///
/// Row by row, try columns `0..n` in increasing order; a column is safe
/// when no earlier queen uses the same column, the same `row - col`
/// diagonal ("\\") or the same `row + col` anti-diagonal ("/"). Those three
/// facts live in boolean arrays, so checking and undoing a placement is
/// O(1). Trying columns in increasing order emits the solutions in
/// lexicographic order without sorting.
///
/// `n = 0` has exactly one solution, the empty board: `vec![vec![]]`.
/// (`n` is a `usize`, so a negative size cannot be passed.)
///
/// O(n!) time in the worst case (far less in practice thanks to pruning),
/// O(n) extra space besides the output.
///
/// ```
/// use dsa::algorithms::backtracking::nqueens::n_queens_solutions;
/// assert_eq!(n_queens_solutions(4), vec![vec![1, 3, 0, 2], vec![2, 0, 3, 1]]);
/// assert!(n_queens_solutions(3).is_empty());
/// ```
pub fn n_queens_solutions(n: usize) -> Vec<Vec<usize>> {
    let mut board = Board::new(n);
    let mut solutions = Vec::new();
    board.place(0, &mut |columns| solutions.push(columns.to_vec()));
    solutions
}

/// The number of solutions for an `n × n` board (1 for n = 0; 92 for n = 8).
/// Same search as [`n_queens_solutions`], without storing the boards.
///
/// O(n!) worst-case time, O(n) space.
///
/// ```
/// use dsa::algorithms::backtracking::nqueens::n_queens_count;
/// assert_eq!(n_queens_count(8), 92);
/// ```
pub fn n_queens_count(n: usize) -> usize {
    let mut board = Board::new(n);
    let mut count = 0;
    board.place(0, &mut |_| count += 1);
    count
}

/// The partial placement plus the three "under attack" tables.
struct Board {
    n: usize,
    /// `columns[r]` = column of the queen in row `r` (rows `0..len`).
    columns: Vec<usize>,
    used_column: Vec<bool>,
    /// Indexed by `row + col` (0..2n-1).
    used_anti_diagonal: Vec<bool>,
    /// Indexed by `row + n - 1 - col` (0..2n-1), i.e. `row - col` shifted
    /// to be non-negative. Checking only one diagonal direction is the
    /// classic bug.
    used_diagonal: Vec<bool>,
}

impl Board {
    fn new(n: usize) -> Self {
        let diagonals = (2 * n).saturating_sub(1);
        Board {
            n,
            columns: Vec::with_capacity(n),
            used_column: vec![false; n],
            used_anti_diagonal: vec![false; diagonals],
            used_diagonal: vec![false; diagonals],
        }
    }

    /// Fills rows `row..n`, calling `found` with each complete placement.
    /// Recursion depth is n.
    fn place(&mut self, row: usize, found: &mut dyn FnMut(&[usize])) {
        if row == self.n {
            found(&self.columns);
            return;
        }
        for col in 0..self.n {
            let (anti, diag) = (row + col, row + self.n - 1 - col);
            if self.used_column[col] || self.used_anti_diagonal[anti] || self.used_diagonal[diag] {
                continue;
            }
            self.set(col, anti, diag, true);
            self.columns.push(col);
            self.place(row + 1, found);
            // Undo, so the next column starts from the same partial board.
            self.columns.pop();
            self.set(col, anti, diag, false);
        }
    }

    fn set(&mut self, col: usize, anti: usize, diag: usize, value: bool) {
        self.used_column[col] = value;
        self.used_anti_diagonal[anti] = value;
        self.used_diagonal[diag] = value;
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn is_valid(solution: &[usize]) -> bool {
        solution.iter().enumerate().all(|(r1, &c1)| {
            solution
                .iter()
                .enumerate()
                .skip(r1 + 1)
                .all(|(r2, &c2)| c1 != c2 && c1.abs_diff(c2) != r2 - r1)
        })
    }

    #[test]
    fn known_counts() {
        let expected = [1, 1, 0, 0, 2, 10, 4, 40, 92];
        for (n, &count) in expected.iter().enumerate() {
            assert_eq!(n_queens_count(n), count, "n = {n}");
            assert_eq!(n_queens_solutions(n).len(), count, "n = {n}");
        }
    }

    #[test]
    fn empty_board_has_one_empty_solution() {
        assert_eq!(n_queens_solutions(0), vec![Vec::<usize>::new()]);
    }

    #[test]
    fn one_queen() {
        assert_eq!(n_queens_solutions(1), vec![vec![0]]);
    }

    #[test]
    fn two_and_three_have_no_partial_boards() {
        assert!(n_queens_solutions(2).is_empty());
        assert!(n_queens_solutions(3).is_empty());
    }

    #[test]
    fn solutions_are_valid_and_sorted() {
        let solutions = n_queens_solutions(6);
        assert!(solutions.iter().all(|s| is_valid(s)));
        assert!(solutions.windows(2).all(|w| w[0] < w[1]));
    }
}
