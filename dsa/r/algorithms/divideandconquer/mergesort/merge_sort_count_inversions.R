# algorithms/divideandconquer/mergesort/merge_sort_count_inversions.R
#
# Merge sort as a divide-and-conquer lesson: while merging two sorted halves
# we can count, for free, how many pairs are out of order.
#
# Naming: the plain sorting lesson already defines `merge_sort()` in
# algorithms/sorting/mergesort, and every top-level R name must be unique
# across this folder, so this file uses a more specific name.
#
# Author: Animesh Kumar Dubey

#' Sort a vector and count its inversions with merge sort.
#'
#' An inversion is a pair of positions `i < j` with `items[i] > items[j]`
#' (equal values are NOT an inversion). Divide: split in half and solve each
#' half recursively (inversions inside each half). Combine: merge the two
#' sorted halves; whenever the next value comes from the RIGHT half, it is
#' smaller than every value still waiting in the left half, so it forms an
#' inversion with each of them: add `remaining left count`, not 1. On a tie
#' take from the LEFT half (`<=`), so equal pairs are never counted.
#' O(n log n) time, O(n) extra space, recursion depth O(log n).
#'
#' @param items Numeric vector (or list of numbers). Not modified.
#' @return `list(sorted = <numeric>, inversions = <double>)`.
#' @examples
#' merge_sort_count_inversions(c(2, 4, 1, 3, 5))$inversions  # 3
merge_sort_count_inversions <- function(items) {
  xs <- as_numeric_vector(items, "items")
  sort_count <- function(a) {
    n <- length(a)
    if (n <= 1L) return(list(sorted = a, inversions = 0))
    mid <- n %/% 2L
    left <- sort_count(a[seq_len(mid)])
    right <- sort_count(a[(mid + 1L):n])
    l <- left$sorted
    r <- right$sorted
    merged <- numeric(n)
    inversions <- left$inversions + right$inversions
    i <- 1L; j <- 1L; k <- 1L
    while (i <= length(l) && j <= length(r)) {
      if (l[i] <= r[j]) {                     # tie: left first, not an inversion
        merged[k] <- l[i]; i <- i + 1L
      } else {
        merged[k] <- r[j]; j <- j + 1L
        inversions <- inversions + (length(l) - i + 1L)   # every waiting left value
      }
      k <- k + 1L
    }
    # One half is used up; copy what is left of the other (already sorted).
    if (i <= length(l)) merged[k:n] <- l[i:length(l)]
    if (j <= length(r)) merged[k:n] <- r[j:length(r)]
    list(sorted = merged, inversions = inversions)
  }
  sort_count(xs)
}
