# algorithms/sorting/mergesort/merge_sort.R
#
# Merge sort (top-down): split, sort both halves, merge.
#
# Contract shared by every sort in algorithms/sorting (see ../README.md):
#   * input: a numeric vector (or a list of numbers) without NA
#   * output: a NEW numeric vector in ascending order
#   * the input is never modified (R arguments are copy-on-modify, so writing
#     into the local copy can never reach the caller's vector)

#' Merge two already sorted vectors into one sorted vector.
#'
#' Takes from `left` on ties, which is what makes merge sort stable.
#'
#' @param left,right Sorted numeric vectors.
#' @return Sorted numeric vector of length `length(left) + length(right)`.
#' @keywords internal
merge_sorted <- function(left, right) {
  out <- numeric(length(left) + length(right))
  i <- 1L; j <- 1L; k <- 1L
  while (i <= length(left) && j <= length(right)) {
    if (left[i] <= right[j]) {
      out[k] <- left[i]; i <- i + 1L
    } else {
      out[k] <- right[j]; j <- j + 1L
    }
    k <- k + 1L
  }
  # One side is exhausted; copy what is left of the other in one go.
  if (i <= length(left)) out[k:length(out)] <- left[i:length(left)]
  if (j <= length(right)) out[k:length(out)] <- right[j:length(right)]
  out
}

#' Merge sort (top-down).
#'
#' Split in half, sort each half recursively, merge. Stable. O(n log n) time
#' in every case, O(n) extra space; recursion depth is only log2(n), so even
#' a million elements stay far below R's nesting limit.
#'
#' @param xs Numeric vector.
#' @return A new sorted numeric vector.
#' @examples
#' merge_sort(c(5, -1, 3, 3))  # -1 3 3 5
merge_sort <- function(xs) {
  a <- as_numeric_vector(xs, "sort input")
  if (length(a) <= 1L) return(a)
  mid <- length(a) %/% 2L
  merge_sorted(merge_sort(a[1:mid]), merge_sort(a[(mid + 1L):length(a)]))
}
