# algorithms/twopointers/pairsum/pair_sum.R
#
# Two-pointer technique: two indices walk through the data (often from both
# ends towards each other) so that each step discards candidates that can
# never be the answer, turning an O(n^2) "try every pair" search into O(n).
#
# Positions in results are 0-based to match the shared fixtures.
#
# Author: Animesh Kumar Dubey

#' Indices of two values in a sorted vector that add up to `target`.
#'
#' If a[i] + a[j] is too small, no pair using a[i] with anything left of j
#' can be big enough, so i moves right; if too big, j moves left. O(n).
#'
#' @param sorted Numeric vector sorted ascending.
#' @param target Wanted sum.
#' @return `c(i, j)` (0-based, i < j) for the first pair found, or `integer(0)`.
#' @examples
#' pair_sum(c(1, 2, 4, 7, 11, 15), 15)  # 2 4
pair_sum <- function(sorted, target) {
  a <- as_numeric_vector(sorted, "sorted")
  i <- 1L
  j <- length(a)
  while (i < j) {
    s <- a[i] + a[j]
    if (s == target) return(c(i - 1L, j - 1L))
    if (s < target) i <- i + 1L else j <- j - 1L
  }
  integer(0)
}
