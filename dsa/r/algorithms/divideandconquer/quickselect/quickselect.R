# algorithms/divideandconquer/quickselect/quickselect.R
#
# Quickselect: quicksort's partition step, but keep only the side that holds
# the answer.
#
# Author: Animesh Kumar Dubey

#' The k-th smallest value (k is 1-based), by quickselect.
#'
#' Equals `sort(items)[k]`: `k = 1` is the minimum, `k = n` the maximum, and
#' duplicates count separately. Works on a copy, in a loop (no recursion):
#' 1. Pivot = the value in the middle of the current range `lo..hi`
#'    (a middle pivot keeps sorted and reverse-sorted input fast).
#' 2. Three-way partition of `lo..hi` into `< pivot | == pivot | > pivot`
#'    (Dutch national flag). Grouping the equal values means an all-equal
#'    range is finished in one pass, where a two-way partition would shrink
#'    it by one element at a time (or loop forever, with a careless Hoare
#'    partition).
#' 3. If `k` falls in the `==` block, the pivot is the answer; otherwise
#'    continue in the `<` or the `>` block only.
#' O(n) average time, O(n^2) worst case (an unlucky pivot every time;
#' a random pivot or median-of-medians guards against it), O(n) space for the copy.
#'
#' @param items Numeric vector (or list of numbers). Not modified.
#' @param k Whole number in `1..length(items)`.
#' @return The k-th smallest value. `tutorial_value_error` when `k < 1` or
#'   `k > length(items)` (so empty input always fails).
#' @examples
#' quickselect(c(3, 2, 1, 5, 6, 4), 2)  # 2
quickselect <- function(items, k) {
  a <- as_numeric_vector(items, "items")
  if (!is.numeric(k) || length(k) != 1L || is.na(k) || k != floor(k) || k < 1 || k > length(a)) {
    raise_value_error(sprintf("k must be a whole number in 1..%d (k is 1-based)", length(a)))
  }
  lo <- 1L
  hi <- length(a)
  repeat {
    pivot <- a[(lo + hi) %/% 2L]
    # Invariant: a[lo..lt-1] < pivot, a[lt..i-1] == pivot, a[gt+1..hi] > pivot.
    lt <- lo
    i <- lo
    gt <- hi
    while (i <= gt) {
      if (a[i] < pivot) {
        a[c(lt, i)] <- a[c(i, lt)]; lt <- lt + 1L; i <- i + 1L
      } else if (a[i] > pivot) {
        a[c(i, gt)] <- a[c(gt, i)]; gt <- gt - 1L
      } else {
        i <- i + 1L
      }
    }
    if (k < lt) {
      hi <- lt - 1L
    } else if (k > gt) {
      lo <- gt + 1L
    } else {
      return(pivot)                         # k is inside the block of pivots
    }
  }
}

# ---- Demo -------------------------------------------------------------------

#' Demo: the k-th smallest value without sorting everything.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript algorithms/divideandconquer/quickselect/quickselect.R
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

    cat("== Quickselect ==\n")
    xs <- c(3, 2, 1, 5, 6, 4)
    for (k in c(1, 2, 6)) show(sprintf("quickselect(c(3, 2, 1, 5, 6, 4), %d)", k), quickselect(xs, k))
    show("quickselect(with duplicates, 4)", quickselect(c(3, 2, 3, 1, 2, 4, 5, 5, 6), 4))
    show("input unchanged", xs)                       # the function works on a copy
    show("quickselect(c(9), 1)", quickselect(c(9), 1))  # edge case: one value
    show("quickselect(xs, 7)", quickselect(xs, 7))      # error path: k out of 1..6
  })
}
