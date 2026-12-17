# algorithms/shortestpath/astar/astar_grid.R
#
# A* search on a grid: Dijkstra's algorithm guided by a heuristic that
# estimates the remaining distance to the goal.
#
# The priority queue is GraphMinHeap from algorithms/graphutil/graph_min_heap.R.
#
# Author: Animesh Kumar Dubey

#' Length of a shortest 4-neighbour path on a grid (A* with Manhattan distance).
#'
#' The grid is a character vector of equal-length rows: '.' open, '#' wall.
#' `start` and `goal` are `c(row, col)`, 0-based, row 0 = first string. Moves:
#' up, down, left, right (expanded in that order), cost 1 each, no diagonals.
#'
#' Each queue entry is ordered by `f = g + h`: `g` = moves so far, `h` =
#' Manhattan distance to the goal. h never overestimates (admissible) and
#' drops by at most 1 per move (consistent), so the first time the goal
#' comes OUT of the queue its g is optimal, and the heuristic only steers
#' the search toward the goal (fewer cells expanded than Dijkstra/BFS). Like
#' ../dijkstra, we use lazy deletion: a cell may be pushed again with a
#' better g, and stale entries are skipped when popped. Heap tie-breaks do not
#' change the returned length.
#' O(RC log(RC)) time, O(RC) space for an R x C grid.
#'
#' @param grid Character vector (or list of strings) of '.' and '#'.
#' @param start,goal `c(row, col)`, 0-based.
#' @return Number of moves, 0 when start == goal, -1 when there is no path
#'   (including a start or goal on a wall); `tutorial_value_error` for an
#'   empty or ragged grid or another character, `tutorial_index_error` for a
#'   start or goal outside the grid.
#' @examples
#' astar_grid(c("...", ".#.", "..."), c(0, 0), c(2, 2))  # 4
astar_grid <- function(grid, start, goal) {
  rows_text <- unlist(grid)
  if (!is.character(rows_text) || length(rows_text) == 0L) raise_value_error("grid must be a non-empty character vector")
  cols <- nchar(rows_text[[1]])
  if (cols == 0L || any(nchar(rows_text) != cols)) raise_value_error("grid rows must be non-empty and of equal length")
  cells <- do.call(rbind, strsplit(rows_text, "", fixed = TRUE))  # matrix of single characters
  if (!all(cells %in% c(".", "#"))) raise_value_error("grid may only contain '.' and '#'")
  rows <- nrow(cells)
  position <- function(p, what) {
    p <- unlist(p)
    if (!is.numeric(p) || length(p) != 2L || anyNA(p) || any(p != floor(p))) raise_value_error(paste(what, "must be c(row, col)"))
    if (p[1] < 0 || p[1] >= rows || p[2] < 0 || p[2] >= cols) {
      raise_tutorial_error(sprintf("%s (%s, %s) is outside the %d x %d grid", what, format(p[1]), format(p[2]), rows, cols),
                           "tutorial_index_error")
    }
    as.integer(p) + 1L  # 1-based (row, col) for the matrix
  }
  s <- position(start, "start")
  g <- position(goal, "goal")
  if (cells[s[1], s[2]] == "#" || cells[g[1], g[2]] == "#") return(-1)
  h <- function(r, c) abs(r - g[1]) + abs(c - g[2])
  moves <- list(c(-1L, 0L), c(1L, 0L), c(0L, -1L), c(0L, 1L))  # up, down, left, right
  best_g <- matrix(Inf, rows, cols)  # best known moves to each cell
  best_g[s[1], s[2]] <- 0
  frontier <- GraphMinHeap$new()
  frontier$push(h(s[1], s[2]), c(0, s))  # key f; value (g, row, col)
  while (!frontier$is_empty()) {
    entry <- frontier$pop()$value
    cost <- entry[1]; r <- entry[2]; c <- entry[3]
    if (cost > best_g[r, c]) next      # stale: a shorter route was pushed later
    if (r == g[1] && c == g[2]) return(cost)
    for (m in moves) {
      nr <- r + m[1]; nc <- c + m[2]
      if (nr < 1L || nr > rows || nc < 1L || nc > cols || cells[nr, nc] == "#") next
      if (cost + 1 < best_g[nr, nc]) {
        best_g[nr, nc] <- cost + 1
        frontier$push(cost + 1 + h(nr, nc), c(cost + 1, nr, nc))
      }
    }
  }
  -1
}

# ---- Demo -------------------------------------------------------------------

#' Demo: the fewest moves between two cells, guided by the Manhattan distance.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript algorithms/shortestpath/astar/astar_grid.R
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

    cat("== A* on a grid ==\n")
    grid <- c("....", ".##.", "...#", "#...")
    show("astar_grid(4 x 4, (0,0) -> (3,3))", astar_grid(grid, c(0, 0), c(3, 3)))
    show("astar_grid(3 x 3, (0,0) -> (2,2))", astar_grid(c("...", ".#.", "..."), c(0, 0), c(2, 2)))
    show("astar_grid(wall between)", astar_grid(c(".#."), c(0, 0), c(0, 2)))  # no path
    show("astar_grid(start == goal)", astar_grid(grid, c(1, 0), c(1, 0)))  # edge case
    show("astar_grid(goal outside)", astar_grid(grid, c(0, 0), c(9, 9)))   # error path
  })
}
