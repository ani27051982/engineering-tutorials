# algorithms/searching/binarysearch/binary_search.R
#
# Binary search family on a sorted (or rotated sorted) vector:
# lower_bound, binary_search (leftmost match) and search_rotated.
#
# Positions in results are 0-based and -1 means "not found", exactly like
# the other five languages (see dsa/r/README.md for why the public API of this
# R folder does not use R's usual 1-based indexing).
#
# Author: Animesh Kumar Dubey

#' Lower bound: first position whose value is >= target.
#'
#' The half-open search window [lo, hi) always contains the answer:
#' everything before `lo` is < target, everything from `hi` on is >= target.
#' The window halves every step, so O(log n) time, O(1) space.
#' `lo + (hi - lo) %/% 2` instead of `(lo + hi) %/% 2` avoids integer overflow
#' in fixed-width languages; it is kept here so the code reads the same.
#'
#' @param xs Numeric vector sorted ascending.
#' @param target Value to locate.
#' @return 0-based insertion point in `[0, length(xs)]`.
#' @examples
#' lower_bound(c(1, 3, 3, 5), 3)  # 1
#' lower_bound(c(1, 3, 3, 5), 4)  # 3
lower_bound <- function(xs, target) {
  xs <- as_numeric_vector(xs, "search input")
  lo <- 0L
  hi <- length(xs)
  while (lo < hi) {
    mid <- lo + (hi - lo) %/% 2L
    if (xs[mid + 1L] < target) lo <- mid + 1L else hi <- mid  # +1: R vectors are 1-based
  }
  lo
}

#' Binary search returning the LEFTMOST match.
#'
#' Built on `lower_bound`, so with duplicates it returns the first one, not
#' whichever copy the halving happens to hit. O(log n).
#'
#' @param xs Numeric vector sorted ascending.
#' @param target Value to find.
#' @return 0-based index of the first occurrence, or -1.
#' @examples
#' binary_search(c(1, 2, 2, 2, 3), 2)  # 1
binary_search <- function(xs, target) {
  xs <- as_numeric_vector(xs, "search input")
  pos <- lower_bound(xs, target)
  if (pos < length(xs) && xs[pos + 1L] == target) pos else -1L
}

#' Search a sorted array that was rotated (e.g. 4 5 6 7 0 1 2).
#'
#' At every step at least one half of the window is in sorted order; check
#' whether the target lies inside that half to decide where to continue.
#' Assumes distinct values. O(log n).
#'
#' @param xs Rotated ascending vector of distinct numbers.
#' @param target Value to find.
#' @return 0-based index, or -1.
#' @examples
#' search_rotated(c(4, 5, 6, 7, 0, 1, 2), 0)  # 4
search_rotated <- function(xs, target) {
  xs <- as_numeric_vector(xs, "search input")
  lo <- 0L
  hi <- length(xs) - 1L
  v <- function(i) xs[i + 1L]  # read with a 0-based index
  while (lo <= hi) {
    mid <- lo + (hi - lo) %/% 2L
    if (v(mid) == target) return(mid)
    if (v(lo) <= v(mid)) {
      # Left half [lo, mid] is sorted.
      if (v(lo) <= target && target < v(mid)) hi <- mid - 1L else lo <- mid + 1L
    } else {
      # Right half [mid, hi] is sorted.
      if (v(mid) < target && target <= v(hi)) lo <- mid + 1L else hi <- mid - 1L
    }
  }
  -1L
}

# ---- Demo -------------------------------------------------------------------

#' Demo: leftmost match, insertion point and search in a rotated array.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript algorithms/searching/binarysearch/binary_search.R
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

    cat("== Binary search ==\n")
    xs <- c(1, 2, 2, 2, 3)
    show("binary_search(c(1, 2, 2, 2, 3), 2)", binary_search(xs, 2))  # leftmost of the three
    show("binary_search(c(1, 2, 2, 2, 3), 4)", binary_search(xs, 4))
    show("lower_bound(c(1, 3, 5), 4)", lower_bound(c(1, 3, 5), 4))
    show("lower_bound(c(1, 3, 5), 9)", lower_bound(c(1, 3, 5), 9))  # edge case: past the end
    show("search_rotated(c(4, 5, 6, 7, 0, 1, 2), 1)", search_rotated(c(4, 5, 6, 7, 0, 1, 2), 1))
    show("binary_search(numeric(0), 1)", binary_search(numeric(0), 1))  # edge case
    show("binary_search(c(1, NA), 1)", binary_search(c(1, NA), 1))      # error path
  })
}
