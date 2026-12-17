# algorithms/divideandconquer/quickselect/quickselect.R
#
# Quickselect: quicksort's partition step, but keep only the side that holds
# the answer.
#
# Author: Animesh Kumar Dubey

#' The k-th smallest value (k is 1-based), by quickselect.
#'
#' Equals `sort(items)[k]`: `k = 1` is the minimum, `k = n` the maximum, and
#' duplicates count separately. Works on a copy, in a loop (no recursion):
#' 1. Pivot = the value in the middle of the current range `lo..hi`
#'    (a middle pivot keeps sorted and reverse-sorted input fast).
#' 2. Three-way partition of `lo..hi` into `< pivot | == pivot | > pivot`
#'    (Dutch national flag). Grouping the equal values means an all-equal
#'    range is finished in one pass, where a two-way partition would shrink
#'    it by one element at a time (or loop forever, with a careless Hoare
#'    partition).
#' 3. If `k` falls in the `==` block, the pivot is the answer; otherwise
#'    continue in the `<` or the `>` block only.
#' O(n) average time, O(n^2) worst case (an unlucky pivot every time;
#' a random pivot or median-of-medians guards against it), O(n) space for the copy.
#'
#' @param items Numeric vector (or list of numbers). Not modified.
#' @param k Whole number in `1..length(items)`.
#' @return The k-th smallest value. `tutorial_value_error` when `k < 1` or
#'   `k > length(items)` (so empty input always fails).
#' @examples
#' quickselect(c(3, 2, 1, 5, 6, 4), 2)  # 2
quickselect <- function(items, k) {
  a <- as_numeric_vector(items, "items")
  if (!is.numeric(k) || length(k) != 1L || is.na(k) || k != floor(k) || k < 1 || k > length(a)) {
    raise_value_error(sprintf("k must be a whole number in 1..%d (k is 1-based)", length(a)))
  }
  lo <- 1L
  hi <- length(a)
  repeat {
    pivot <- a[(lo + hi) %/% 2L]
    # Invariant: a[lo..lt-1] < pivot, a[lt..i-1] == pivot, a[gt+1..hi] > pivot.
    lt <- lo
    i <- lo
    gt <- hi
    while (i <= gt) {
      if (a[i] < pivot) {
        a[c(lt, i)] <- a[c(i, lt)]; lt <- lt + 1L; i <- i + 1L
      } else if (a[i] > pivot) {
        a[c(i, gt)] <- a[c(gt, i)]; gt <- gt - 1L
      } else {
        i <- i + 1L
      }
    }
    if (k < lt) {
      hi <- lt - 1L
    } else if (k > gt) {
      lo <- gt + 1L
    } else {
      return(pivot)                         # k is inside the block of pivots
    }
  }
}
