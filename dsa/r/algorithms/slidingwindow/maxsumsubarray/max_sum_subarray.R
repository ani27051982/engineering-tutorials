# algorithms/slidingwindow/maxsumsubarray/max_sum_subarray.R
#
# Fixed-size sliding window: keep the window's sum up to date in O(1) per
# step instead of re-adding k numbers for every window.
#
# Author: Animesh Kumar Dubey

#' Largest sum of `k` consecutive elements.
#'
#' Sum the first window, then slide it one step at a time: add the element
#' that enters on the right and subtract the one that leaves on the left.
#' The best sum starts as the FIRST window's sum, not 0, so an all-negative
#' input still gets its true (negative) answer. There are `n - k + 1`
#' windows; the loop must reach the last one.
#' O(n) time, O(1) extra space.
#'
#' @param nums Numeric vector (or list of numbers); negatives allowed.
#' @param k Window size, a whole number in `1..length(nums)`.
#' @return The largest window sum. `tutorial_value_error` when `k < 1` or
#'   `k > length(nums)` (so empty input always fails).
#' @examples
#' max_sum_subarray(c(2, 1, 5, 1, 3, 2), 3)  # 9
max_sum_subarray <- function(nums, k) {
  xs <- as_numeric_vector(nums, "nums")
  if (!is.numeric(k) || length(k) != 1L || is.na(k) || k != floor(k) || k < 1 || k > length(xs)) {
    raise_value_error(sprintf("k must be a whole number in 1..%d", length(xs)))
  }
  window <- sum(xs[seq_len(k)])
  best <- window
  for (right in seq_len(length(xs) - k) + k) {   # right = k+1 .. n
    window <- window + xs[right] - xs[right - k]
    if (window > best) best <- window
  }
  best
}

# ---- Demo -------------------------------------------------------------------

#' Demo: a fixed window that adds the new value and drops the old one.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript algorithms/slidingwindow/maxsumsubarray/max_sum_subarray.R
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

    cat("== Maximum sum subarray of size k ==\n")
    show("max_sum_subarray(c(2, 1, 5, 1, 3, 2), 3)", max_sum_subarray(c(2, 1, 5, 1, 3, 2), 3))
    show("max_sum_subarray(all negative, 2)", max_sum_subarray(c(-8, -3, -6, -2, -5, -4), 2))
    show("max_sum_subarray(c(4, 1), 2)", max_sum_subarray(c(4, 1), 2))  # edge case: k = n
    show("max_sum_subarray(c(4, 1), 3)", max_sum_subarray(c(4, 1), 3))  # error path
  })
}
