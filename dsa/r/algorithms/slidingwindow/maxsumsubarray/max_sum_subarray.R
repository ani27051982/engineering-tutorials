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
