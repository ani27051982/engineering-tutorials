# algorithms/divideandconquer/closestpair/closest_pair.R
#
# Closest pair of points in the plane, the classic O(n log n) divide and
# conquer. Distances stay SQUARED throughout: with integer coordinates the
# squared distance is an exact whole number, while sqrt() would round.
#
# Author: Animesh Kumar Dubey

#' Turn points into x and y vectors (private helper).
#'
#' Accepts a list of `c(x, y)` pairs (the fixture shape) or a 2-column matrix.
#'
#' @param points Candidate input.
#' @return `list(x = <numeric>, y = <numeric>)`.
#' @keywords internal
more_point_columns <- function(points) {
  if (is.matrix(points)) {
    if (ncol(points) != 2L || !is.numeric(points) || anyNA(points)) {
      raise_value_error("points matrix must have two numeric columns: x, y")
    }
    return(list(x = as.numeric(points[, 1]), y = as.numeric(points[, 2])))
  }
  if (!is.list(points)) raise_value_error("points must be a list of c(x, y) pairs")
  pairs <- lapply(points, unlist)
  ok <- vapply(pairs, function(p) is.numeric(p) && length(p) == 2L && !anyNA(p), logical(1))
  if (!all(ok)) raise_value_error("every point must be a pair c(x, y)")
  list(x = vapply(pairs, `[`, numeric(1), 1L), y = vapply(pairs, `[`, numeric(1), 2L))
}

#' Squared distance between the two closest points.
#'
#' Steps:
#' 1. Sort the points by x (then y).
#' 2. `solve(lo, hi)`: with 3 or fewer points, compare every pair. Otherwise
#'    split at the middle point (x = `mid_x`), solve both halves and let
#'    `best` be the smaller answer.
#' 3. A closer pair can only straddle the split if both points lie in the
#'    strip `(x - mid_x)^2 < best`. Walk the strip in y order and compare
#'    each point with the following ones while `(dy)^2 < best`; a packing
#'    argument shows that is at most a handful of points, so the strip is O(n).
#'    Forgetting the strip misses pairs that straddle the split.
#' 4. To get the strip in y order without sorting at every level, `solve`
#'    also returns its points sorted by y, built by MERGING the two halves'
#'    y-sorted lists (exactly as merge sort does).
#' O(n log n) time, O(n) space, recursion depth O(log n).
#'
#' @param points List of `c(x, y)` pairs, or a 2-column matrix; at least 2.
#' @return The squared Euclidean distance (0 for duplicate points).
#'   `tutorial_value_error` for fewer than 2 points.
#' @examples
#' closest_pair(list(c(0, 0), c(3, 4), c(10, 10)))  # 25
closest_pair <- function(points) {
  cols <- more_point_columns(points)
  if (length(cols$x) < 2L) raise_value_error("closest_pair needs at least 2 points")
  by_x <- order(cols$x, cols$y)
  px <- cols$x[by_x]
  py <- cols$y[by_x]
  dist2 <- function(i, j) (px[i] - px[j])^2 + (py[i] - py[j])^2

  # Merge two vectors of point positions, each sorted by y, into one.
  merge_by_y <- function(a, b) {
    out <- integer(length(a) + length(b))
    i <- 1L; j <- 1L
    for (k in seq_along(out)) {
      if (j > length(b) || (i <= length(a) && py[a[i]] <= py[b[j]])) {
        out[k] <- a[i]; i <- i + 1L
      } else {
        out[k] <- b[j]; j <- j + 1L
      }
    }
    out
  }

  # Points lo..hi (1-based, inclusive, at least 2). Returns the best squared
  # distance and the positions lo..hi sorted by y.
  solve <- function(lo, hi) {
    if (hi - lo < 3L) {                     # 2 or 3 points: brute force
      best <- Inf
      for (i in lo:(hi - 1L)) for (j in (i + 1L):hi) best <- min(best, dist2(i, j))
      return(list(best = best, by_y = (lo:hi)[order(py[lo:hi])]))
    }
    mid <- (lo + hi) %/% 2L
    mid_x <- px[mid]
    left <- solve(lo, mid)
    right <- solve(mid + 1L, hi)
    best <- min(left$best, right$best)
    by_y <- merge_by_y(left$by_y, right$by_y)
    strip <- by_y[(px[by_y] - mid_x)^2 < best]   # still in y order
    for (a in seq_along(strip)) {
      b <- a + 1L
      while (b <= length(strip) && (py[strip[b]] - py[strip[a]])^2 < best) {
        best <- min(best, dist2(strip[a], strip[b]))
        b <- b + 1L
      }
    }
    list(best = best, by_y = by_y)
  }
  solve(1L, length(px))$best
}

# ---- Demo -------------------------------------------------------------------

#' Demo: the squared distance of the closest pair, found by divide and conquer.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript algorithms/divideandconquer/closestpair/closest_pair.R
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

    cat("== Closest pair of points ==\n")
    pts <- list(c(2, 3), c(12, 30), c(40, 50), c(5, 1), c(12, 10), c(3, 4))
    show("closest_pair(6 points)", closest_pair(pts))  # (2,3)-(3,4): 1 + 1
    # Squared distances stay exact integers; take the root only at the end.
    show("sqrt(closest_pair((0,0), (3,4)))", sqrt(closest_pair(list(c(0, 0), c(3, 4)))))
    show("closest_pair(duplicate points)", closest_pair(list(c(1, 1), c(5, 5), c(1, 1))))  # edge case
    show("closest_pair(one point)", closest_pair(list(c(0, 0))))  # error path
  })
}
