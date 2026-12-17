# algorithms/searching/linearsearch/linear_search.R
#
# Linear search: check every element from left to right.
#
# Positions in results are 0-based and -1 means "not found", exactly like
# the other five languages (see dsa/r/README.md for why the public API of this
# R folder does not use R's usual 1-based indexing).
#
# Author: Animesh Kumar Dubey

#' Linear search: scan left to right.
#'
#' Works on unsorted data. O(n) time, O(1) space.
#'
#' @param xs Numeric vector (any order).
#' @param target Value to find.
#' @return 0-based index of the first match, or -1.
#' @examples
#' linear_search(c(4, 2, 7, 2), 2)  # 1
linear_search <- function(xs, target) {
  xs <- as_numeric_vector(xs, "search input")
  for (i in seq_along(xs)) {
    if (xs[i] == target) return(i - 1L)
  }
  -1L
}
