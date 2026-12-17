# algorithms/searching/interpolationsearch/interpolation_search.R
#
# Interpolation search: guess where the target should be from the values at
# the ends of the window, like opening a phone book near "S" for "Smith".
#
# Positions in results are 0-based and -1 means "not found", exactly like
# the other five languages (see dsa/r/README.md).
#
# Author: Animesh Kumar Dubey

#' Interpolation search returning the LEFTMOST match.
#'
#' Window `[lo, hi]` (0-based, inclusive). While the target lies between the
#' window's end values, probe
#'   `pos = lo + ((target - a[lo]) * (hi - lo)) %/% (a[hi] - a[lo])`,
#' the position the target would have if the values grew linearly. The
#' numerator is >= 0 and the denominator > 0, so floor division is safe. When
#' `a[lo] == a[hi]` the whole window equals the target (it lies between them),
#' so probe `lo` instead of dividing by zero. On a hit, step left over equal
#' values (they are contiguous) to return the leftmost copy.
#' O(log log n) probes expected on uniformly spread values, O(n) worst case
#' (e.g. exponentially growing values), O(1) space.
#'
#' @param xs Numeric vector sorted ascending (duplicates allowed).
#' @param target Value to find.
#' @return 0-based index of the first occurrence, or -1.
#' @examples
#' interpolation_search(c(10, 20, 30, 40, 50), 40)  # 3
interpolation_search <- function(xs, target) {
  a <- as_numeric_vector(xs, "search input")
  if (!is.numeric(target) || length(target) != 1L || is.na(target)) raise_value_error("target must be a single number")
  v <- function(i) a[i + 1]  # read with a 0-based index
  lo <- 0
  hi <- length(a) - 1
  while (lo <= hi && v(lo) <= target && target <= v(hi)) {
    pos <- if (v(hi) == v(lo)) {
      lo  # whole window is one value (== target): avoid dividing by zero
    } else {
      # Parenthesise the product: in R, %/% binds tighter than *.
      lo + ((target - v(lo)) * (hi - lo)) %/% (v(hi) - v(lo))
    }
    if (v(pos) == target) {
      while (pos > 0 && v(pos - 1) == target) pos <- pos - 1
      return(pos)
    }
    if (v(pos) < target) lo <- pos + 1 else hi <- pos - 1
  }
  -1L
}

# ---- Demo -------------------------------------------------------------------

#' Demo: guessing the position from the value on evenly spread data.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript algorithms/searching/interpolationsearch/interpolation_search.R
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

    cat("== Interpolation search ==\n")
    xs <- c(10, 20, 30, 40, 50)
    show("interpolation_search(10..50, 40)", interpolation_search(xs, 40))
    show("interpolation_search(10..50, 35)", interpolation_search(xs, 35))
    show("interpolation_search(rep(7, 5), 7)", interpolation_search(rep(7, 5), 7))  # edge case: no division by zero
    show("interpolation_search(c(1, NA), 1)", interpolation_search(c(1, NA), 1))    # error path
  })
}
