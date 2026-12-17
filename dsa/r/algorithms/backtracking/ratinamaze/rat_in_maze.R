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

# ---- Demo -------------------------------------------------------------------

#' Demo: every path through a small maze as D/L/R/U moves.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript algorithms/backtracking/ratinamaze/rat_in_maze.R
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

    cat("== Rat in a maze ==\n")
    maze <- list(c(1, 0, 0, 0), c(1, 1, 0, 1), c(1, 1, 0, 0), c(0, 1, 1, 1))
    show("rat_in_maze(4 x 4 maze)", rat_in_maze(maze))
    show("length(rat_in_maze(open 3 x 3))", length(rat_in_maze(matrix(1, 3, 3))))
    show("rat_in_maze(start blocked)", rat_in_maze(list(c(0, 1), c(1, 1))))  # edge case
    show("rat_in_maze(list(c(1, 2)))", rat_in_maze(list(c(1, 2))))         # error path: cells are 0/1
  })
}
