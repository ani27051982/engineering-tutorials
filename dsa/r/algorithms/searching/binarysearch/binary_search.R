# algorithms/searching/binarysearch/binary_search.R
#
# Binary search family on a sorted (or rotated sorted) vector:
# lower_bound, binary_search (leftmost match) and search_rotated.
#
# Positions in results are 0-based and -1 means "not found", exactly like
# the other five languages (see dsa/r/README.md for why the public API of this
# R folder does not use R's usual 1-based indexing).
#
# Author: Animesh Kumar Dubey

#' Lower bound: first position whose value is >= target.
#'
#' The half-open search window [lo, hi) always contains the answer:
#' everything before `lo` is < target, everything from `hi` on is >= target.
#' The window halves every step, so O(log n) time, O(1) space.
#' `lo + (hi - lo) %/% 2` instead of `(lo + hi) %/% 2` avoids integer overflow
#' in fixed-width languages; it is kept here so the code reads the same.
#'
#' @param xs Numeric vector sorted ascending.
#' @param target Value to locate.
#' @return 0-based insertion point in `[0, length(xs)]`.
#' @examples
#' lower_bound(c(1, 3, 3, 5), 3)  # 1
#' lower_bound(c(1, 3, 3, 5), 4)  # 3
lower_bound <- function(xs, target) {
  xs <- as_numeric_vector(xs, "search input")
  lo <- 0L
  hi <- length(xs)
  while (lo < hi) {
    mid <- lo + (hi - lo) %/% 2L
    if (xs[mid + 1L] < target) lo <- mid + 1L else hi <- mid  # +1: R vectors are 1-based
  }
  lo
}

#' Binary search returning the LEFTMOST match.
#'
#' Built on `lower_bound`, so with duplicates it returns the first one, not
#' whichever copy the halving happens to hit. O(log n).
#'
#' @param xs Numeric vector sorted ascending.
#' @param target Value to find.
#' @return 0-based index of the first occurrence, or -1.
#' @examples
#' binary_search(c(1, 2, 2, 2, 3), 2)  # 1
binary_search <- function(xs, target) {
  xs <- as_numeric_vector(xs, "search input")
  pos <- lower_bound(xs, target)
  if (pos < length(xs) && xs[pos + 1L] == target) pos else -1L
}

#' Search a sorted array that was rotated (e.g. 4 5 6 7 0 1 2).
#'
#' At every step at least one half of the window is in sorted order; check
#' whether the target lies inside that half to decide where to continue.
#' Assumes distinct values. O(log n).
#'
#' @param xs Rotated ascending vector of distinct numbers.
#' @param target Value to find.
#' @return 0-based index, or -1.
#' @examples
#' search_rotated(c(4, 5, 6, 7, 0, 1, 2), 0)  # 4
search_rotated <- function(xs, target) {
  xs <- as_numeric_vector(xs, "search input")
  lo <- 0L
  hi <- length(xs) - 1L
  v <- function(i) xs[i + 1L]  # read with a 0-based index
  while (lo <= hi) {
    mid <- lo + (hi - lo) %/% 2L
    if (v(mid) == target) return(mid)
    if (v(lo) <= v(mid)) {
      # Left half [lo, mid] is sorted.
      if (v(lo) <= target && target < v(mid)) hi <- mid - 1L else lo <- mid + 1L
    } else {
      # Right half [mid, hi] is sorted.
      if (v(mid) < target && target <= v(hi)) lo <- mid + 1L else hi <- mid - 1L
    }
  }
  -1L
}
