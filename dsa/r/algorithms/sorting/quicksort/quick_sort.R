# algorithms/sorting/quicksort/quick_sort.R
#
# Quick sort: median-of-three pivot, three-way partition, recursion on the
# smaller side only.
#
# Contract shared by every sort in algorithms/sorting (see ../README.md):
#   * input: a numeric vector (or a list of numbers) without NA
#   * output: a NEW numeric vector in ascending order
#   * the input is never modified (R arguments are copy-on-modify, so writing
#     into the local copy can never reach the caller's vector)
#
# R note on in-place algorithms: a helper that receives a vector, changes one
# element and returns it copies the whole vector on every call. So the
# working vector `a` stays a local of the outer function and the nested
# helpers write to it with `<<-` (super-assignment); R then updates `a` in
# place, so a swap is O(1).
#
# Author: Animesh Kumar Dubey

#' Quick sort with median-of-three pivot and three-way partitioning.
#'
#' Average O(n log n), worst case O(n^2) (made very unlikely by the
#' median-of-three pivot), O(log n) extra space. Not stable.
#'
#' Two classic bugs are guarded against (see tests/regression):
#' * **sorted input**: always taking the first element as pivot makes every
#'   split 0 / n-1, giving O(n^2) time and n-deep recursion. Median-of-three
#'   picks the true middle of a sorted range.
#' * **deep recursion**: we recurse only into the *smaller* side and loop on
#'   the larger side, so the depth is at most log2(n) whatever the input.
#' Three-way partitioning (< pivot | == pivot | > pivot) also keeps inputs
#' with many duplicates at O(n log n) instead of O(n^2).
#'
#' @param xs Numeric vector.
#' @return A new sorted numeric vector.
#' @examples
#' quick_sort(c(3, 1, 2, 3))  # 1 2 3 3
quick_sort <- function(xs) {
  a <- as_numeric_vector(xs, "sort input")  # our private working copy

  swap <- function(i, j) {
    tmp <- a[i]
    a[i] <<- a[j]
    a[j] <<- tmp
  }

  # Median of a[lo], a[mid], a[hi] (by value).
  median_of_three <- function(lo, hi) {
    mid <- lo + (hi - lo) %/% 2L
    x <- a[lo]; y <- a[mid]; z <- a[hi]
    if ((x <= y && y <= z) || (z <= y && y <= x)) return(y)
    if ((y <= x && x <= z) || (z <= x && x <= y)) return(x)
    z
  }

  sort_range <- function(lo, hi) {
    while (lo < hi) {
      pivot <- median_of_three(lo, hi)
      # Dutch national flag partition. Invariant during the scan:
      #   a[lo..lt-1] < pivot, a[lt..i-1] == pivot, a[gt+1..hi] > pivot.
      lt <- lo; i <- lo; gt <- hi
      while (i <= gt) {
        if (a[i] < pivot) {
          swap(lt, i); lt <- lt + 1L; i <- i + 1L
        } else if (a[i] > pivot) {
          swap(i, gt); gt <- gt - 1L
        } else {
          i <- i + 1L
        }
      }
      # Recurse on the smaller side, iterate on the larger one.
      if (lt - lo < hi - gt) {
        sort_range(lo, lt - 1L)
        lo <- gt + 1L
      } else {
        sort_range(gt + 1L, hi)
        hi <- lt - 1L
      }
    }
  }

  sort_range(1L, length(a))
  a
}
