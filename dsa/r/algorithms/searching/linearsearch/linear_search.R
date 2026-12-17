# algorithms/searching/linearsearch/linear_search.R
#
# Linear search: check every element from left to right.
#
# Positions in results are 0-based and -1 means "not found", exactly like
# the other five languages (see dsa/r/README.md for why the public API of this
# R folder does not use R's usual 1-based indexing).
#
# Author: Animesh Kumar Dubey

#' Linear search: scan left to right.
#'
#' Works on unsorted data. O(n) time, O(1) space.
#'
#' @param xs Numeric vector (any order).
#' @param target Value to find.
#' @return 0-based index of the first match, or -1.
#' @examples
#' linear_search(c(4, 2, 7, 2), 2)  # 1
linear_search <- function(xs, target) {
  xs <- as_numeric_vector(xs, "search input")
  for (i in seq_along(xs)) {
    if (xs[i] == target) return(i - 1L)
  }
  -1L
}

# ---- Demo -------------------------------------------------------------------

#' Demo: scanning from the front for the first match.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript algorithms/searching/linearsearch/linear_search.R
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

    cat("== Linear search ==\n")
    show("linear_search(c(4, 2, 7, 2), 2)", linear_search(c(4, 2, 7, 2), 2))
    show("linear_search(c(4, 2, 7), 9)", linear_search(c(4, 2, 7), 9))
    show("linear_search(numeric(0), 1)", linear_search(numeric(0), 1))  # edge case
    show("linear_search(c(1, NA), 1)", linear_search(c(1, NA), 1))      # error path
  })
}
