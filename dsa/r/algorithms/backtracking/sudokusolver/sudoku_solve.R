# algorithms/backtracking/sudokusolver/sudoku_solve.R
#
# Sudoku solver: plain backtracking over the empty cells.
# Rows and columns are numbered 1..9 here (R style); the 3x3 box of a cell
# starts at row 3 * ((r - 1) %/% 3) + 1. Integer division (%/%) matters:
# with ordinary division the box origin would be a fraction.
#
# Author: Animesh Kumar Dubey

#' Turn a sudoku grid into a 9x9 numeric matrix (private helper).
#'
#' Accepts a 9x9 matrix or a list of 9 rows of 9 numbers (the fixture shape).
#'
#' @param grid Candidate grid.
#' @return A 9x9 numeric matrix; `tutorial_value_error` for any other shape.
#' @keywords internal
more_sudoku_matrix <- function(grid) {
  if (is.matrix(grid)) {
    if (!identical(dim(grid), c(9L, 9L)) || !is.numeric(grid)) {
      raise_value_error("grid must be 9 rows of 9 numbers")
    }
    return(matrix(as.numeric(grid), 9L, 9L))
  }
  rows <- if (is.list(grid)) lapply(grid, unlist) else NULL
  if (length(rows) != 9L || !all(vapply(rows, function(r) is.numeric(r) && length(r) == 9L, logical(1)))) {
    raise_value_error("grid must be 9 rows of 9 numbers")
  }
  matrix(unlist(rows), 9L, 9L, byrow = TRUE)
}

#' Can digit `v` go at row `r`, column `c` of `g`? (private helper)
#'
#' Checks the row, the column and the 3x3 box. The cell itself must be 0.
#' O(1) (27 cells).
#'
#' @param g 9x9 numeric matrix.
#' @param r,c 1-based row and column.
#' @param v Digit 1..9.
#' @return TRUE or FALSE.
#' @keywords internal
more_sudoku_fits <- function(g, r, c, v) {
  br <- 3L * ((r - 1L) %/% 3L) + 1L
  bc <- 3L * ((c - 1L) %/% 3L) + 1L
  !(any(g[r, ] == v) || any(g[, c] == v) || any(g[br:(br + 2L), bc:(bc + 2L)] == v))
}

#' Solve a 9x9 sudoku by backtracking.
#'
#' Steps:
#' 1. Validate, in this order: 9 rows of 9 cells; every value a whole number
#'    in 0..9; the givens do not already clash in a row, column or box.
#' 2. List the empty cells (0) in row-major order.
#' 3. `fill(k)`: try digits 1..9 ascending in the k-th empty cell; for each
#'    digit that fits, write it and recurse on `k + 1`; if the recursion
#'    fails, try the next digit. When no digit works, reset the cell to 0
#'    (forgetting this leaves stale digits that block later tries) and
#'    report failure to the caller, which then tries ITS next digit.
#' With several solutions, this order returns the first one found.
#' Exponential time in the worst case (9^empty cells); recursion depth is at
#' most 81. The input is never modified.
#'
#' @param grid 9x9 matrix or list of 9 rows; 0 marks an empty cell.
#' @return The solved grid as a 9x9 numeric matrix. `tutorial_value_error` for
#'   a wrong shape, a value outside 0..9, clashing givens, or no solution.
#' @examples
#' # solved <- sudoku_solve(puzzle); solved[1, ]
sudoku_solve <- function(grid) {
  g <- more_sudoku_matrix(grid)
  if (anyNA(g) || any(g < 0 | g > 9 | g != floor(g))) {
    raise_value_error("every cell must be a whole number in 0..9")
  }
  for (r in 1:9) {
    for (c in 1:9) {
      v <- g[r, c]
      if (v == 0) next
      g[r, c] <- 0                       # test the given against the OTHER cells
      if (!more_sudoku_fits(g, r, c, v)) raise_value_error("the givens already clash")
      g[r, c] <- v
    }
  }
  empties <- which(t(g) == 0) - 1L       # row-major order, 0-based linear positions
  empty_rows <- empties %/% 9L + 1L
  empty_cols <- empties %% 9L + 1L

  fill <- function(k) {
    if (k > length(empties)) return(TRUE)
    r <- empty_rows[k]
    c <- empty_cols[k]
    for (v in 1:9) {
      if (more_sudoku_fits(g, r, c, v)) {
        g[r, c] <<- v
        if (fill(k + 1L)) return(TRUE)
      }
    }
    g[r, c] <<- 0                        # undo before backtracking
    FALSE
  }
  if (!fill(1L)) raise_value_error("the sudoku has no solution")
  g
}
