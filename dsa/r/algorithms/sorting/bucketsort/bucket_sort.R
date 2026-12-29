# algorithms/sorting/bucketsort/bucket_sort.R
#
# Bucket sort: spread the values over n equal-width buckets covering
# [min, max], sort each (small) bucket, concatenate.
#
# Contract shared by every sort in algorithms/sorting (see ../README.md):
#   * input: a numeric vector (or a list of numbers) without NA
#   * output: a NEW numeric vector in ascending order
#   * the input is never modified (R arguments are copy-on-modify, so writing
#     into the local copy can never reach the caller's vector)
#
# Author: Animesh Kumar Dubey

#' Bucket sort with n buckets and insertion sort inside each bucket.
#'
#' The bucket of x (0-based) is `(x - min) * n %/% (max - min + 1)`. The
#' "+ 1" keeps the maximum in bucket n - 1 (dividing by `max - min` would
#' send it to bucket n, one past the end). The mapping is monotone, so every
#' value in bucket b is <= every value in bucket b + 1, and concatenating the
#' sorted buckets gives a sorted vector. Values are distributed in input order
#' and insertion sort (algorithms/sorting/insertionsort) is stable, so the
#' whole sort happens to be stable too.
#' O(n) expected time when values are spread evenly (about one per bucket),
#' O(n^2) worst case (everything in one bucket), O(n) extra space.
#' `(x - min) * n` exceeds 32 bits for wide ranges; R doubles are exact up to
#' 2^53. Past that the quotient is rounded. Rounding never reverses the order
#' of two values, but for a span above 2^52 it can lift the index of the largest
#' values one past the end, so the index is capped at the last bucket.
#'
#' @param xs Numeric vector.
#' @return A new sorted numeric vector.
#' @examples
#' bucket_sort(c(29, 25, 3, 49, 9, 37, 21, 43))  # 3 9 21 25 29 37 43 49
bucket_sort <- function(xs) {
  a <- as_numeric_vector(xs, "sort input")
  n <- length(a)
  if (n <= 1L) return(a)
  low <- min(a)
  width <- max(a) - low + 1
  buckets <- vector("list", n)  # n empty (NULL) buckets
  for (x in a) {
    b <- ((x - low) * n) %/% width + 1  # parenthesised: %/% binds tighter than *
    b <- min(b, n)  # rounding can lift b to n + 1 when the span is above 2^52
    buckets[[b]] <- c(buckets[[b]], x)  # buckets stay tiny on average
  }
  unlist(lapply(buckets, function(bucket) if (is.null(bucket)) numeric(0) else insertion_sort(bucket)))
}

# ---- Demo -------------------------------------------------------------------

#' Demo: Bucket sort on small inputs, the edge cases and the error path.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript algorithms/sorting/bucketsort/bucket_sort.R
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

    cat("== Bucket sort ==\n")
    show("bucket_sort(29, 25, 3, 49, 9, 37, 21, 43)", bucket_sort(c(29, 25, 3, 49, 9, 37, 21, 43)))
    show("bucket_sort(c(2, 2, 1, 1)) (duplicates)", bucket_sort(c(2, 2, 1, 1)))
    show("bucket_sort(1:6) (already sorted)", bucket_sort(1:6))
    show("bucket_sort(6:1) (reversed)", bucket_sort(6:1))
    show("bucket_sort(numeric(0))", bucket_sort(numeric(0)))  # edge case: empty in, empty out
    show("bucket_sort(c(0.42, 0.32, 0.23, 0.52))", bucket_sort(c(0.42, 0.32, 0.23, 0.52)))  # fractions work too
    show("bucket_sort(c(3, NA))", bucket_sort(c(3, NA)))  # error path
  })
}
