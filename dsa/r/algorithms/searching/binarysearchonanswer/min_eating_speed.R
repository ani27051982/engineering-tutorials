# algorithms/searching/binarysearchonanswer/min_eating_speed.R
#
# Binary search on the answer, worked example 3 ("Koko eating bananas"): the
# slowest eating speed that finishes every pile within h hours.
#
# Author: Animesh Kumar Dubey

#' Minimum integer eating speed k >= 1 with sum(ceiling(p / k)) <= h.
#'
#' Each hour Koko eats up to k bananas from ONE pile, so pile p takes
#' `ceiling(p / k)` hours. Hours needed only fall as k grows (monotone), and
#' k = max(piles) needs exactly one hour per pile, so the answer lies in
#' `[1, max(piles)]`: binary-search the first k that fits. The ceiling is
#' computed in whole numbers as `(p + k - 1) %/% k`, which stays exact for
#' huge piles where floating-point `ceiling(p / k)` could round the wrong way.
#' O(n log(max pile)) time, O(1) extra space.
#'
#' @param piles Numeric vector of positive whole-number pile sizes.
#' @param h Hours available, a whole number >= length(piles).
#' @return The minimum speed; `tutorial_value_error` for empty piles, a pile
#'   <= 0 or h < length(piles) (each pile needs at least one hour).
#' @examples
#' min_eating_speed(c(3, 6, 7, 11), 8)  # 4
min_eating_speed <- function(piles, h) {
  p <- as_numeric_vector(piles, "piles")
  if (length(p) == 0L) raise_value_error("piles must not be empty")
  if (any(p <= 0) || any(p != floor(p))) raise_value_error("every pile must be a positive whole number")
  h <- as_whole_count(h, "h")
  if (h < length(p)) raise_value_error("h must be at least the number of piles")
  hours_at <- function(k) sum((p + k - 1) %/% k)
  lo <- 1
  hi <- max(p)
  # Invariant: speed hi is fast enough; every speed below lo is too slow.
  while (lo < hi) {
    mid <- lo + (hi - lo) %/% 2
    if (hours_at(mid) <= h) hi <- mid else lo <- mid + 1
  }
  lo
}
