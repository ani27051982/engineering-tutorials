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
