# algorithms/sorting/selectionsort/selection_sort.R
#
# Selection sort: repeatedly select the minimum of the unsorted suffix and
# swap it to the front of that suffix.
#
# Contract shared by every sort in algorithms/sorting (see ../README.md):
#   * input: a numeric vector (or a list of numbers) without NA
#   * output: a NEW numeric vector in ascending order
#   * the input is never modified (R arguments are copy-on-modify, so writing
#     into the local copy can never reach the caller's vector)
#
# Author: Animesh Kumar Dubey

#' Selection sort.
#'
#' Invariant: before step i, `a[1..i-1]` holds the i-1 smallest values in
#' order. Step i finds the minimum of `a[i..n]` (the FIRST one on ties) and
#' swaps it into position i. Exactly n(n-1)/2 comparisons whatever the input,
#' so O(n^2) time in every case, but at most n-1 swaps (useful when writes are
#' expensive). O(1) extra space. NOT stable: the long-distance swap can jump
#' an element over an equal one (2a 2b 1 becomes 1 2b 2a).
#'
#' @param xs Numeric vector.
#' @return A new sorted numeric vector.
#' @examples
#' selection_sort(c(64, 25, 12, 22, 11))  # 11 12 22 25 64
selection_sort <- function(xs) {
  a <- as_numeric_vector(xs, "sort input")
  n <- length(a)
  if (n < 2L) return(a)
  for (i in seq_len(n - 1L)) {
    smallest <- i
    for (j in (i + 1L):n) {
      if (a[j] < a[smallest]) smallest <- j  # strict: keeps the first minimum
    }
    if (smallest != i) a[c(i, smallest)] <- a[c(smallest, i)]
  }
  a
}
