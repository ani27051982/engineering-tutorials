# algorithms/twopointers/threesum/three_sum.R
#
# 3-sum: sort once, fix the first value, then run the two-pointer pair search
# (see ../pairsum) on the rest. O(n^2) instead of O(n^3).
#
# Author: Animesh Kumar Dubey

#' All distinct value triplets that add up to `target`.
#'
#' Sorts a copy; for every position `i` (skipping a value equal to the
#' previous one, so each first value is used once) two pointers `lo = i + 1`
#' and `hi = n` walk inwards: a sum too small moves `lo` right, too large
#' moves `hi` left. After a hit, `lo` skips past equal values and `hi` moves
#' left, so the same value triplet is never reported twice.
#' Because the input is sorted, every triplet comes out ascending and the
#' list comes out in lexicographic order.
#' O(n^2) time, O(n) extra space for the sorted copy.
#'
#' @param nums Numeric vector (or list of numbers). Not modified.
#' @param target The wanted sum (any number, not only 0).
#' @return List of length-3 numeric vectors `c(a, b, c)`, `a <= b <= c`,
#'   in lexicographic order; `list()` when there is none (or < 3 numbers).
#' @examples
#' three_sum(c(-1, 0, 1, 2, -1, -4), 0)  # list(c(-1, -1, 2), c(-1, 0, 1))
three_sum <- function(nums, target) {
  a <- sort(as_numeric_vector(nums, "nums"))
  if (!is.numeric(target) || length(target) != 1L || is.na(target)) {
    raise_value_error("target must be a single number")
  }
  n <- length(a)
  out <- list()
  for (i in seq_len(max(0L, n - 2L))) {
    if (i > 1L && a[i] == a[i - 1L]) next     # same first value: same triplets again
    lo <- i + 1L
    hi <- n
    while (lo < hi) {
      s <- a[i] + a[lo] + a[hi]
      if (s < target) {
        lo <- lo + 1L
      } else if (s > target) {
        hi <- hi - 1L
      } else {
        out[[length(out) + 1L]] <- c(a[i], a[lo], a[hi])
        lo <- lo + 1L
        while (lo < hi && a[lo] == a[lo - 1L]) lo <- lo + 1L
        hi <- hi - 1L
      }
    }
  }
  out
}
