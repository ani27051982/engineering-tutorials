# algorithms/twopointers/threesum/three_sum.R
#
# 3-sum: sort once, fix the first value, then run the two-pointer pair search
# (see ../pairsum) on the rest. O(n^2) instead of O(n^3).
#
# Author: Animesh Kumar Dubey

#' All distinct value triplets that add up to `target`.
#'
#' Sorts a copy; for every position `i` (skipping a value equal to the
#' previous one, so each first value is used once) two pointers `lo = i + 1`
#' and `hi = n` walk inwards: a sum too small moves `lo` right, too large
#' moves `hi` left. After a hit, `lo` skips past equal values and `hi` moves
#' left, so the same value triplet is never reported twice.
#' Because the input is sorted, every triplet comes out ascending and the
#' list comes out in lexicographic order.
#' O(n^2) time, O(n) extra space for the sorted copy.
#'
#' @param nums Numeric vector (or list of numbers). Not modified.
#' @param target The wanted sum (any number, not only 0).
#' @return List of length-3 numeric vectors `c(a, b, c)`, `a <= b <= c`,
#'   in lexicographic order; `list()` when there is none (or < 3 numbers).
#' @examples
#' three_sum(c(-1, 0, 1, 2, -1, -4), 0)  # list(c(-1, -1, 2), c(-1, 0, 1))
three_sum <- function(nums, target) {
  a <- sort(as_numeric_vector(nums, "nums"))
  if (!is.numeric(target) || length(target) != 1L || is.na(target)) {
    raise_value_error("target must be a single number")
  }
  n <- length(a)
  out <- list()
  for (i in seq_len(max(0L, n - 2L))) {
    if (i > 1L && a[i] == a[i - 1L]) next     # same first value: same triplets again
    lo <- i + 1L
    hi <- n
    while (lo < hi) {
      s <- a[i] + a[lo] + a[hi]
      if (s < target) {
        lo <- lo + 1L
      } else if (s > target) {
        hi <- hi - 1L
      } else {
        out[[length(out) + 1L]] <- c(a[i], a[lo], a[hi])
        lo <- lo + 1L
        while (lo < hi && a[lo] == a[lo - 1L]) lo <- lo + 1L
        hi <- hi - 1L
      }
    }
  }
  out
}

# ---- Demo -------------------------------------------------------------------

#' Demo: sort, fix one value, and close two pointers on the rest.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript algorithms/twopointers/threesum/three_sum.R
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

    cat("== Three sum ==\n")
    show("three_sum(c(-1, 0, 1, 2, -1, -4), 0)", three_sum(c(-1, 0, 1, 2, -1, -4), 0))
    show("three_sum(1:6, 10)", three_sum(1:6, 10))
    show("three_sum(c(0, 0, 0, 0), 0)", three_sum(c(0, 0, 0, 0), 0))  # duplicates reported once
    show("three_sum(c(1, 2), 3)", three_sum(c(1, 2), 3))              # edge case: fewer than 3
    show("three_sum(c(1, 2, 3), \"6\")", three_sum(c(1, 2, 3), "6"))  # error path
  })
}
