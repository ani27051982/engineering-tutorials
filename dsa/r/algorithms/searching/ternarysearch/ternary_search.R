# algorithms/searching/ternarysearch/ternary_search.R
#
# Ternary search: find the peak of a unimodal sequence by comparing the
# values at the two third-points and discarding a third of the range.
#
# Positions in results are 0-based (see dsa/r/README.md).
#
# Author: Animesh Kumar Dubey

#' Index of the maximum of a strictly unimodal vector (ternary search).
#'
#' Precondition: strictly increasing, then strictly decreasing (either part may
#' be empty, so a strictly monotone vector qualifies). With `lo = 0`,
#' `hi = n - 1`, while more than 3 elements remain: `m1 = lo + (hi - lo) %/% 3`,
#' `m2 = hi - (hi - lo) %/% 3`. If `a[m1] < a[m2]`, m1 is on the rising slope,
#' so the peak is right of m1 (`lo = m1 + 1`); otherwise the peak is left of m2
#' (`hi = m2 - 1`; equal values can only happen with the peak strictly between
#' m1 and m2, so this is still safe). Finally scan the last <= 3 elements and
#' return the first index of the largest. Plateaus (equal neighbours) break the
#' precondition and may give a non-maximum: `c(0,0,0,0,0,0,0,9,0)` gives 0.
#' O(log n) comparisons (log base 3/2), O(1) space. The same idea finds the
#' extremum of a unimodal FUNCTION on a real interval.
#'
#' @param xs Numeric vector, strictly unimodal.
#' @return 0-based index of the maximum; `tutorial_empty_error` when empty.
#' @examples
#' ternary_search(c(1, 3, 5, 7, 6, 2))  # 3
ternary_search <- function(xs) {
  a <- as_numeric_vector(xs, "search input")
  if (length(a) == 0L) raise_empty_error("ternary search")
  v <- function(i) a[i + 1]  # read with a 0-based index
  lo <- 0
  hi <- length(a) - 1
  while (hi - lo > 2) {
    m1 <- lo + (hi - lo) %/% 3
    m2 <- hi - (hi - lo) %/% 3
    if (v(m1) < v(m2)) lo <- m1 + 1 else hi <- m2 - 1
  }
  best <- lo
  for (i in seq_len(hi - lo) + lo) if (v(i) > v(best)) best <- i
  best
}
