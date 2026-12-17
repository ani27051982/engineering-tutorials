# algorithms/backtracking/nqueens/n_queens.R
#
# N-queens: place n queens on an n x n board so that no two share a row, a
# column or a diagonal. One queen per row, so a solution is the vector of
# queen COLUMNS for rows 0..n-1 (0-based, like the other languages).
#
# Author: Animesh Kumar Dubey

#' Backtracking search shared by the two public functions (private helper).
#'
#' Rows are filled top to bottom; in each row the columns are tried
#' 0..n-1, so solutions are found in lexicographic order. Three logical
#' vectors make the attack test O(1):
#' * `col_used[c]`         column c is taken;
#' * `diag_used[r + c]`    the "/" diagonal (constant r + c) is taken;
#' * `anti_used[r - c + n]` the "\\" diagonal (constant r - c) is taken.
#' (Checking only one diagonal direction is the classic bug.)
#'
#' @param n Board size (validated by the caller).
#' @param keep TRUE to collect the solutions, FALSE to only count them.
#' @return `list(count = , solutions = )`.
#' @keywords internal
more_n_queens_search <- function(n, keep) {
  col_used <- logical(n)
  diag_used <- logical(2L * n)          # r + c in 0..2n-2  -> index r + c + 1
  anti_used <- logical(2L * n)          # r - c in -(n-1)..n-1 -> index r - c + n
  cols <- integer(n)
  count <- 0
  solutions <- list()
  place <- function(r) {                # r is the 0-based row to fill
    if (r == n) {
      count <<- count + 1
      if (keep) solutions[[length(solutions) + 1L]] <<- as.numeric(cols)
      return(invisible(NULL))
    }
    for (c in 0:(n - 1L)) {
      d <- r + c + 1L
      a <- r - c + n
      if (col_used[c + 1L] || diag_used[d] || anti_used[a]) next
      col_used[c + 1L] <<- TRUE; diag_used[d] <<- TRUE; anti_used[a] <<- TRUE
      cols[r + 1L] <<- c
      place(r + 1L)
      col_used[c + 1L] <<- FALSE; diag_used[d] <<- FALSE; anti_used[a] <<- FALSE  # undo
    }
  }
  if (n == 0L) {
    return(list(count = 1, solutions = list(numeric(0))))  # one way to place no queens
  }
  place(0L)
  list(count = count, solutions = solutions)
}

#' All solutions of the n-queens puzzle.
#'
#' Backtracking: place a queen in row r in the first free column, recurse to
#' row r + 1, and undo the placement when the recursion returns. A dead end
#' (no safe column) simply returns, which backtracks to the previous row.
#' O(n!) time in the worst case (far fewer nodes in practice thanks to the
#' pruning), O(n) space besides the output.
#'
#' @param n Non-negative whole board size.
#' @return List of numeric vectors (queen column per row, 0-based), sorted
#'   lexicographically. `n = 0` gives `list(numeric(0))` (the empty board),
#'   n = 2 and 3 give `list()`. `tutorial_value_error` when `n < 0`.
#' @examples
#' n_queens_solutions(4)  # list(c(1, 3, 0, 2), c(2, 0, 3, 1))
n_queens_solutions <- function(n) {
  n <- as.integer(as_whole_count(n, "n"))
  more_n_queens_search(n, keep = TRUE)$solutions
}

#' Number of solutions of the n-queens puzzle.
#'
#' Same search as [n_queens_solutions()] without storing the boards.
#' O(n!) worst-case time, O(n) space.
#'
#' @param n Non-negative whole board size.
#' @return The count, a double (`n_queens_count(8)` is 92).
#'   `tutorial_value_error` when `n < 0`.
#' @examples
#' n_queens_count(8)  # 92
n_queens_count <- function(n) {
  n <- as.integer(as_whole_count(n, "n"))
  more_n_queens_search(n, keep = FALSE)$count
}
