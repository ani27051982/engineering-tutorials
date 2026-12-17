# algorithms/searching/binarysearchonanswer/integer_sqrt.R
#
# Binary search on the answer: search a range of candidate answers instead
# of an array, using a yes/no predicate that flips exactly once.
#
# Author: Animesh Kumar Dubey

#' Integer square root by binary search on the answer.
#'
#' "Binary search on the answer": we never search an array; we search the
#' range of possible answers [0, n] for the largest r with r * r <= n.
#' The predicate r * r <= n is TRUE then FALSE as r grows, which is all
#' binary search needs. O(log n).
#'
#' @param n A non-negative whole number.
#' @return floor(sqrt(n)) as a number.
#' @examples
#' integer_sqrt(17)  # 4
integer_sqrt <- function(n) {
  if (!is.numeric(n) || length(n) != 1L || is.na(n) || n < 0 || n != floor(n)) {
    raise_value_error("integer_sqrt needs a single non-negative whole number")
  }
  lo <- 0
  hi <- n
  # Invariant: lo * lo <= n, and every r > hi has r * r > n.
  while (lo < hi) {
    mid <- lo + (hi - lo + 1) %/% 2  # round up so `lo <- mid` always makes progress
    if (mid * mid <= n) lo <- mid else hi <- mid - 1
  }
  lo
}
