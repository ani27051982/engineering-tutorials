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

# ---- Demo -------------------------------------------------------------------

#' Demo: solving a classic puzzle by backtracking, and rejecting clashing givens.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript algorithms/backtracking/sudokusolver/sudoku_solve.R
#'
#' The block runs only when Rscript executes this file as a script, where
#' `sys.nframe()` is 0. load_all.R, run_tests.R and
#' dsa_r_check_unique_names() source the file from inside a function
#' (`sys.nframe() > 0`), so for them it does nothing; the demo's helpers live
#' inside local() so it adds no top-level names either.
if (sys.nframe() == 0L) {
  # Load every lesson the way the tests do. source() runs at top level so
  # that load_all.R can find its own folder from the path it was given.
  source(local({
    script <- grep("^--file=", commandArgs(trailingOnly = FALSE), value = TRUE)[[1L]]
    dir <- dirname(normalizePath(sub("^--file=", "", script)))
    while (!file.exists(file.path(dir, "load_all.R"))) {
      if (identical(dirname(dir), dir)) stop("cannot find load_all.R above ", script)
      dir <- dirname(dir)
    }
    file.path(dir, "load_all.R")
  }))
  local({
    # fmt(): one value as text; vectors and lists in [..], strings quoted.
    fmt <- function(x) {
      if (is.null(x)) return("NULL")
      if (is.environment(x)) return(paste0("<", class(x)[[1L]], ">"))
      if (is.list(x)) return(paste0("[", paste(vapply(x, fmt, ""), collapse = ", "), "]"))
      text <- if (is.character(x)) sprintf("\"%s\"", x) else
        vapply(x, function(v) format(v, scientific = FALSE, digits = 10), "")
      if (length(x) == 1L) text else paste0("[", paste(text, collapse = ", "), "]")
    }
    # show(): print "label -> value"; a tutorial error is caught and printed,
    # so the demo can show an error path and keep going.
    show <- function(label, expr) {
      value <- tryCatch(fmt(expr), tutorial_error = function(e) paste("error:", conditionMessage(e)))
      cat(label, " -> ", value, "\n", sep = "")
    }
    say <- function(...) cat(sprintf(...), "\n", sep = "")

    cat("== Sudoku solver ==\n")
    puzzle <- rbind(
      c(5, 3, 0, 0, 7, 0, 0, 0, 0), c(6, 0, 0, 1, 9, 5, 0, 0, 0), c(0, 9, 8, 0, 0, 0, 0, 6, 0),
      c(8, 0, 0, 0, 6, 0, 0, 0, 3), c(4, 0, 0, 8, 0, 3, 0, 0, 1), c(7, 0, 0, 0, 2, 0, 0, 0, 6),
      c(0, 6, 0, 0, 0, 0, 2, 8, 0), c(0, 0, 0, 4, 1, 9, 0, 0, 5), c(0, 0, 0, 0, 8, 0, 0, 7, 9))
    solved <- sudoku_solve(puzzle)
    say("solved (0 = blank in the input, %d blanks):", sum(puzzle == 0))
    for (r in 1:9) say("  %s", paste(solved[r, ], collapse = " "))
    say("input unchanged -> %s", identical(puzzle[1, ], c(5, 3, 0, 0, 7, 0, 0, 0, 0)))
    show("empty grid, first row", sudoku_solve(matrix(0, 9, 9))[1, ])  # edge case: first solution in order
    clash <- puzzle; clash[1, 3] <- 5  # two 5s in row 1
    show("sudoku_solve(clashing givens)", sudoku_solve(clash))          # error path
  })
}
