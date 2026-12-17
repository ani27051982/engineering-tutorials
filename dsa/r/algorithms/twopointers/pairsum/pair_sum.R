# algorithms/twopointers/pairsum/pair_sum.R
#
# Two-pointer technique: two indices walk through the data (often from both
# ends towards each other) so that each step discards candidates that can
# never be the answer, turning an O(n^2) "try every pair" search into O(n).
#
# Positions in results are 0-based to match the shared fixtures.
#
# Author: Animesh Kumar Dubey

#' Indices of two values in a sorted vector that add up to `target`.
#'
#' If a[i] + a[j] is too small, no pair using a[i] with anything left of j
#' can be big enough, so i moves right; if too big, j moves left. O(n).
#'
#' @param sorted Numeric vector sorted ascending.
#' @param target Wanted sum.
#' @return `c(i, j)` (0-based, i < j) for the first pair found, or `integer(0)`.
#' @examples
#' pair_sum(c(1, 2, 4, 7, 11, 15), 15)  # 2 4
pair_sum <- function(sorted, target) {
  a <- as_numeric_vector(sorted, "sorted")
  i <- 1L
  j <- length(a)
  while (i < j) {
    s <- a[i] + a[j]
    if (s == target) return(c(i - 1L, j - 1L))
    if (s < target) i <- i + 1L else j <- j - 1L
  }
  integer(0)
}

# ---- Demo -------------------------------------------------------------------

#' Demo: two indices in a sorted vector whose values add up to the target.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript algorithms/twopointers/pairsum/pair_sum.R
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

    cat("== Pair sum ==\n")
    show("pair_sum(c(1, 2, 4, 7, 11, 15), 15)", pair_sum(c(1, 2, 4, 7, 11, 15), 15))
    show("pair_sum(c(1, 2, 3), 7)", pair_sum(c(1, 2, 3), 7))
    show("pair_sum(c(5), 10)", pair_sum(c(5), 10))          # edge case: one value cannot pair with itself
    show("pair_sum(c(1, NA), 2)", pair_sum(c(1, NA), 2))    # error path
  })
}
