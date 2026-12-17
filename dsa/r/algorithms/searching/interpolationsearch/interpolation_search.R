# algorithms/searching/interpolationsearch/interpolation_search.R
#
# Interpolation search: guess where the target should be from the values at
# the ends of the window, like opening a phone book near "S" for "Smith".
#
# Positions in results are 0-based and -1 means "not found", exactly like
# the other five languages (see dsa/r/README.md).
#
# Author: Animesh Kumar Dubey

#' Interpolation search returning the LEFTMOST match.
#'
#' Window `[lo, hi]` (0-based, inclusive). While the target lies between the
#' window's end values, probe
#'   `pos = lo + ((target - a[lo]) * (hi - lo)) %/% (a[hi] - a[lo])`,
#' the position the target would have if the values grew linearly. The
#' numerator is >= 0 and the denominator > 0, so floor division is safe. When
#' `a[lo] == a[hi]` the whole window equals the target (it lies between them),
#' so probe `lo` instead of dividing by zero. On a hit, step left over equal
#' values (they are contiguous) to return the leftmost copy.
#' O(log log n) probes expected on uniformly spread values, O(n) worst case
#' (e.g. exponentially growing values), O(1) space.
#'
#' @param xs Numeric vector sorted ascending (duplicates allowed).
#' @param target Value to find.
#' @return 0-based index of the first occurrence, or -1.
#' @examples
#' interpolation_search(c(10, 20, 30, 40, 50), 40)  # 3
interpolation_search <- function(xs, target) {
  a <- as_numeric_vector(xs, "search input")
  if (!is.numeric(target) || length(target) != 1L || is.na(target)) raise_value_error("target must be a single number")
  v <- function(i) a[i + 1]  # read with a 0-based index
  lo <- 0
  hi <- length(a) - 1
  while (lo <= hi && v(lo) <= target && target <= v(hi)) {
    pos <- if (v(hi) == v(lo)) {
      lo  # whole window is one value (== target): avoid dividing by zero
    } else {
      # Parenthesise the product: in R, %/% binds tighter than *.
      lo + ((target - v(lo)) * (hi - lo)) %/% (v(hi) - v(lo))
    }
    if (v(pos) == target) {
      while (pos > 0 && v(pos - 1) == target) pos <- pos - 1
      return(pos)
    }
    if (v(pos) < target) lo <- pos + 1 else hi <- pos - 1
  }
  -1L
}
