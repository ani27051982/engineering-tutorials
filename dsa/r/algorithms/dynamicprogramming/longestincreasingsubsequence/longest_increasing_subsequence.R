# algorithms/dynamicprogramming/longestincreasingsubsequence/longest_increasing_subsequence.R
#
# Longest STRICTLY increasing subsequence (LIS).
#
# Two functions, two techniques:
# * lis_length()   patience sorting with a lower-bound binary search, O(n log n);
# * lis_sequence() the textbook O(n^2) DP, run from the right, so that one
#                  left-to-right scan can rebuild the *canonical* answer (the
#                  LIS whose list of indices is lexicographically smallest).
# Patience sorting finds the right LENGTH but its piles rebuild a different
# (equally long) subsequence, which is why the two are kept apart.
#
# Author: Animesh Kumar Dubey

#' Length of the longest strictly increasing subsequence (patience sorting).
#'
#' Invariant: after reading a prefix, `tails[k]` is the smallest value that
#' can end a strictly increasing subsequence of length `k`, so `tails` is
#' itself strictly increasing and can be binary-searched. Each new value `x`
#' replaces the first tail that is `>= x` (lower bound) or, if none is, is
#' appended (the LIS grows by one). Using the lower bound, not the upper
#' bound, is what makes the subsequence *strictly* increasing: an equal value
#' replaces a tail instead of extending it, so `c(7, 7, 7)` has length 1.
#' O(n log n) time, O(n) space (the plain DP is O(n^2)).
#'
#' @param nums Numeric vector (or list of numbers).
#' @return The LIS length (0 for an empty input), as a double.
#' @examples
#' lis_length(c(10, 9, 2, 5, 3, 7, 101, 18))  # 4
lis_length <- function(nums) {
  xs <- as_numeric_vector(nums, "nums")
  tails <- numeric(0)
  size <- 0L
  for (x in xs) {
    # Lower bound: first position k in tails[1..size] with tails[k] >= x.
    lo <- 1L
    hi <- size + 1L
    while (lo < hi) {
      mid <- (lo + hi) %/% 2L
      if (tails[mid] < x) lo <- mid + 1L else hi <- mid
    }
    tails[lo] <- x             # lo == size + 1 appends
    if (lo > size) size <- lo
  }
  as.numeric(size)
}

#' The canonical longest strictly increasing subsequence.
#'
#' Among all longest strictly increasing subsequences, returns the one whose
#' list of positions is lexicographically smallest (the earliest elements
#' win). Steps:
#' 1. `best[i]` = length of the longest strictly increasing subsequence that
#'    STARTS at position `i`, filled right to left:
#'    `best[i] = 1 + max(best[j])` over `j > i` with `nums[j] > nums[i]`.
#' 2. `need = max(best)`. Scan left to right and take `nums[i]` when
#'    `best[i] == need` and it is larger than the last value taken; then
#'    `need` drops by one. Taking the earliest such position is safe because
#'    `best[i] == need` guarantees the rest can still be completed.
#' O(n^2) time, O(n) space.
#'
#' @param nums Numeric vector (or list of numbers).
#' @return Numeric vector holding the subsequence (`numeric(0)` for empty input).
#' @examples
#' lis_sequence(c(10, 9, 2, 5, 3, 7, 101, 18))  # 2 5 7 101
lis_sequence <- function(nums) {
  xs <- as_numeric_vector(nums, "nums")
  n <- length(xs)
  if (n == 0L) return(numeric(0))
  best <- rep(1, n)
  for (i in rev(seq_len(n))) {
    for (j in seq_len(n - i) + i) {          # j = i+1 .. n (empty when i == n)
      if (xs[j] > xs[i] && best[j] + 1 > best[i]) best[i] <- best[j] + 1
    }
  }
  need <- max(best)
  out <- numeric(need)
  taken <- 0L
  for (i in seq_len(n)) {
    if (need == 0) break
    if (best[i] == need && (taken == 0L || xs[i] > out[taken])) {
      taken <- taken + 1L
      out[taken] <- xs[i]
      need <- need - 1
    }
  }
  out
}

# ---- Demo -------------------------------------------------------------------

#' Demo: the LIS length (patience sorting) and one canonical LIS.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript algorithms/dynamicprogramming/longestincreasingsubsequence/longest_increasing_subsequence.R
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

    cat("== Longest increasing subsequence ==\n")
    xs <- c(10, 9, 2, 5, 3, 7, 101, 18)
    show("lis_length(10, 9, 2, 5, 3, 7, 101, 18)", lis_length(xs))
    show("lis_sequence(10, 9, 2, 5, 3, 7, 101, 18)", lis_sequence(xs))
    show("lis_length(c(7, 7, 7, 7))", lis_length(c(7, 7, 7, 7)))  # strictly increasing: 1
    show("lis_sequence(numeric(0))", lis_sequence(numeric(0)))     # edge case
    show("lis_length(c(1, NA))", lis_length(c(1, NA)))             # error path
  })
}
