# algorithms/backtracking/ratinamaze/rat_in_maze.R
#
# Rat in a maze: every simple path from the top-left to the bottom-right cell
# of a 0/1 grid, moving Down, Left, Right or Up through open cells (1).
#
# Author: Animesh Kumar Dubey

#' Turn a maze into a numeric matrix (private helper).
#'
#' Accepts a matrix or a list of rows (the fixture shape).
#'
#' @param grid Candidate grid.
#' @return Numeric matrix of 0/1; `tutorial_value_error` for an empty grid,
#'   an empty first row, ragged rows or any value other than 0 and 1.
#' @keywords internal
more_maze_matrix <- function(grid) {
  if (is.matrix(grid)) {
    m <- grid
  } else {
    if (!is.list(grid) || length(grid) == 0L) raise_value_error("the maze must have at least one row")
    rows <- lapply(grid, unlist)
    width <- length(rows[[1]])
    if (width == 0L) raise_value_error("the first row of the maze is empty")
    if (any(lengths(rows) != width)) raise_value_error("every row must have the same length")
    m <- matrix(unlist(rows), nrow = length(rows), byrow = TRUE)
  }
  if (nrow(m) == 0L || ncol(m) == 0L) raise_value_error("the maze must not be empty")
  if (!is.numeric(m) || anyNA(m) || !all(m == 0 | m == 1)) raise_value_error("maze cells must be 0 or 1")
  m
}

#' Every simple path through a 0/1 maze, from top-left to bottom-right.
#'
#' Backtracking: from the current cell try the moves D (row + 1), L
#' (col - 1), R (col + 1), U (row - 1) in that order, into cells that are
#' inside the grid, open (1) and not already on the path. Mark a cell on
#' entry and UNMARK it on exit, so other paths may use it later (forgetting
#' to unmark loses paths). Reaching the bottom-right cell records the move
#' string. D < L < R < U alphabetically, so the paths come out sorted; they
#' are sorted anyway to make the contract explicit.
#' O(4^(rows * cols)) time in the worst case; recursion depth at most
#' rows * cols.
#'
#' @param grid Matrix or list of rows of 0/1 values; rectangular grids allowed.
#' @return Character vector of move strings, sorted ascending. A blocked start
#'   or end gives `character(0)`; a 1x1 open grid gives `""` (one empty path).
#' @examples
#' rat_in_maze(list(c(1, 1), c(1, 1)))  # "DR" "RD"
rat_in_maze <- function(grid) {
  m <- more_maze_matrix(grid)
  rows <- nrow(m)
  cols <- ncol(m)
  if (m[1, 1] == 0 || m[rows, cols] == 0) return(character(0))
  move_names <- c("D", "L", "R", "U")
  d_row <- c(1L, 0L, 0L, -1L)
  d_col <- c(0L, -1L, 1L, 0L)
  seen <- matrix(FALSE, rows, cols)
  path <- character(0)
  out <- character(0)
  go <- function(r, c) {
    if (r == rows && c == cols) {
      out <<- c(out, paste(path, collapse = ""))
      return(invisible(NULL))
    }
    seen[r, c] <<- TRUE
    for (k in 1:4) {
      nr <- r + d_row[k]
      nc <- c + d_col[k]
      if (nr >= 1L && nr <= rows && nc >= 1L && nc <= cols && m[nr, nc] == 1 && !seen[nr, nc]) {
        path <<- c(path, move_names[k])
        go(nr, nc)
        path <<- path[-length(path)]
      }
    }
    seen[r, c] <<- FALSE                  # unmark: the cell is free for other paths
  }
  go(1L, 1L)
  sort(out, method = "radix")             # byte order, the same in every locale
}
