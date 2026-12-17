# algorithms/searching/ternarysearch/ternary_search.R
#
# Ternary search: find the peak of a unimodal sequence by comparing the
# values at the two third-points and discarding a third of the range.
#
# Positions in results are 0-based (see dsa/r/README.md).
#
# Author: Animesh Kumar Dubey

#' Index of the maximum of a strictly unimodal vector (ternary search).
#'
#' Precondition: strictly increasing, then strictly decreasing (either part may
#' be empty, so a strictly monotone vector qualifies). With `lo = 0`,
#' `hi = n - 1`, while more than 3 elements remain: `m1 = lo + (hi - lo) %/% 3`,
#' `m2 = hi - (hi - lo) %/% 3`. If `a[m1] < a[m2]`, m1 is on the rising slope,
#' so the peak is right of m1 (`lo = m1 + 1`); otherwise the peak is left of m2
#' (`hi = m2 - 1`; equal values can only happen with the peak strictly between
#' m1 and m2, so this is still safe). Finally scan the last <= 3 elements and
#' return the first index of the largest. Plateaus (equal neighbours) break the
#' precondition and may give a non-maximum: `c(0,0,0,0,0,0,0,9,0)` gives 0.
#' O(log n) comparisons (log base 3/2), O(1) space. The same idea finds the
#' extremum of a unimodal FUNCTION on a real interval.
#'
#' @param xs Numeric vector, strictly unimodal.
#' @return 0-based index of the maximum; `tutorial_empty_error` when empty.
#' @examples
#' ternary_search(c(1, 3, 5, 7, 6, 2))  # 3
ternary_search <- function(xs) {
  a <- as_numeric_vector(xs, "search input")
  if (length(a) == 0L) raise_empty_error("ternary search")
  v <- function(i) a[i + 1]  # read with a 0-based index
  lo <- 0
  hi <- length(a) - 1
  while (hi - lo > 2) {
    m1 <- lo + (hi - lo) %/% 3
    m2 <- hi - (hi - lo) %/% 3
    if (v(m1) < v(m2)) lo <- m1 + 1 else hi <- m2 - 1
  }
  best <- lo
  for (i in seq_len(hi - lo) + lo) if (v(i) > v(best)) best <- i
  best
}

# ---- Demo -------------------------------------------------------------------

#' Demo: the peak of a unimodal sequence.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript algorithms/searching/ternarysearch/ternary_search.R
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

    cat("== Ternary search ==\n")
    show("ternary_search(c(1, 3, 5, 7, 6, 2))", ternary_search(c(1, 3, 5, 7, 6, 2)))
    show("ternary_search(1:10)", ternary_search(1:10))  # monotone counts as unimodal
    show("ternary_search(c(4))", ternary_search(c(4)))  # edge case
    show("ternary_search(numeric(0))", ternary_search(numeric(0)))  # error path
  })
}
