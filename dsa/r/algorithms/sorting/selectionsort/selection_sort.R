# algorithms/sorting/selectionsort/selection_sort.R
#
# Selection sort: repeatedly select the minimum of the unsorted suffix and
# swap it to the front of that suffix.
#
# Contract shared by every sort in algorithms/sorting (see ../README.md):
#   * input: a numeric vector (or a list of numbers) without NA
#   * output: a NEW numeric vector in ascending order
#   * the input is never modified (R arguments are copy-on-modify, so writing
#     into the local copy can never reach the caller's vector)
#
# Author: Animesh Kumar Dubey

#' Selection sort.
#'
#' Invariant: before step i, `a[1..i-1]` holds the i-1 smallest values in
#' order. Step i finds the minimum of `a[i..n]` (the FIRST one on ties) and
#' swaps it into position i. Exactly n(n-1)/2 comparisons whatever the input,
#' so O(n^2) time in every case, but at most n-1 swaps (useful when writes are
#' expensive). O(1) extra space. NOT stable: the long-distance swap can jump
#' an element over an equal one (2a 2b 1 becomes 1 2b 2a).
#'
#' @param xs Numeric vector.
#' @return A new sorted numeric vector.
#' @examples
#' selection_sort(c(64, 25, 12, 22, 11))  # 11 12 22 25 64
selection_sort <- function(xs) {
  a <- as_numeric_vector(xs, "sort input")
  n <- length(a)
  if (n < 2L) return(a)
  for (i in seq_len(n - 1L)) {
    smallest <- i
    for (j in (i + 1L):n) {
      if (a[j] < a[smallest]) smallest <- j  # strict: keeps the first minimum
    }
    if (smallest != i) a[c(i, smallest)] <- a[c(smallest, i)]
  }
  a
}

# ---- Demo -------------------------------------------------------------------

#' Demo: Selection sort on small inputs, the edge cases and the error path.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript algorithms/sorting/selectionsort/selection_sort.R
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

    cat("== Selection sort ==\n")
    show("selection_sort(64, 25, 12, 22, 11)", selection_sort(c(64, 25, 12, 22, 11)))
    show("selection_sort(c(2, 2, 1, 1)) (duplicates)", selection_sort(c(2, 2, 1, 1)))
    show("selection_sort(1:6) (already sorted)", selection_sort(1:6))
    show("selection_sort(6:1) (reversed)", selection_sort(6:1))
    show("selection_sort(numeric(0))", selection_sort(numeric(0)))  # edge case: empty in, empty out

    show("selection_sort(c(3, NA))", selection_sort(c(3, NA)))  # error path
  })
}
