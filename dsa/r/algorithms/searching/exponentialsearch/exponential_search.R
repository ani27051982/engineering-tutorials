# algorithms/searching/exponentialsearch/exponential_search.R
#
# Exponential (galloping, doubling) search: double a bound until it passes
# the target, then binary-search the last doubling step.
#
# Positions in results are 0-based and -1 means "not found", exactly like
# the other five languages (see dsa/r/README.md).
#
# Author: Animesh Kumar Dubey

#' Exponential search returning the LEFTMOST match.
#'
#' `bound = 1, 2, 4, ...` while `items[bound] < target`. When the doubling
#' stops, every index below `bound %/% 2` was passed over and holds a value
#' below the target, so a lower bound over the half-open range
#' `[bound %/% 2, min(bound, n - 1) + 1)` finds the leftmost copy. Index 0 is
#' never skipped (the range starts at 0 when bound = 1) and the last index is
#' always inside the final range. O(log i) time, where i is the answer's
#' position, so it beats plain binary search when the target is near the
#' front of a long (or unbounded) list; O(1) space.
#'
#' @param xs Numeric vector sorted ascending (duplicates allowed).
#' @param target Value to find.
#' @return 0-based index of the first occurrence, or -1.
#' @examples
#' exponential_search(c(2, 3, 4, 10, 40, 41, 42), 10)  # 3
exponential_search <- function(xs, target) {
  a <- as_numeric_vector(xs, "search input")
  if (!is.numeric(target) || length(target) != 1L || is.na(target)) raise_value_error("target must be a single number")
  n <- length(a)
  if (n == 0L) return(-1L)
  bound <- 1
  while (bound < n && a[bound + 1] < target) bound <- bound * 2
  lo <- bound %/% 2
  hi <- min(bound, n - 1) + 1  # half-open [lo, hi)
  while (lo < hi) {
    mid <- lo + (hi - lo) %/% 2
    if (a[mid + 1] < target) lo <- mid + 1 else hi <- mid
  }
  if (lo < n && a[lo + 1] == target) lo else -1L
}

# ---- Demo -------------------------------------------------------------------

#' Demo: doubling a bound, then binary search inside it.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript algorithms/searching/exponentialsearch/exponential_search.R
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

    cat("== Exponential search ==\n")
    xs <- c(2, 3, 4, 10, 40, 41, 42)
    show("exponential_search(xs, 10)", exponential_search(xs, 10))
    show("exponential_search(xs, 2)", exponential_search(xs, 2))
    show("exponential_search(xs, 5)", exponential_search(xs, 5))
    show("exponential_search(numeric(0), 1)", exponential_search(numeric(0), 1))  # edge case
    show("exponential_search(xs, NA)", exponential_search(xs, NA))              # error path
  })
}
