# algorithms/sorting/sorting.R
#
# Five comparison/non-comparison sorts written out by hand. In real R code
# you would call sort() or order(); these exist to show how sorting works.
#
# Contract shared by every function here:
#   * input: a numeric vector without NA (integers or doubles)
#   * output: a NEW numeric vector in ascending order
#   * the input is never modified
#
# R note on "never mutate the input": R arguments are copy-on-modify, so a
# function that assigns into its argument silently works on a private copy.
# In Java, Python or Go the same code would overwrite the caller's array,
# which is why the other languages copy explicitly.
#
# R note on in-place algorithms: a helper that receives a vector, changes
# one element and returns it copies the whole vector on every call. Quick
# sort and heap sort therefore keep the working vector `a` as a local of the
# outer function and let their nested helpers write to it with `<<-`
# (super-assignment). R then updates `a` in place, so a swap is O(1).

#' Insertion sort.
#'
#' Grows a sorted prefix one element at a time, shifting larger elements one
#' place right to open a gap. Stable. O(n^2) time in general, O(n) when the
#' input is already (nearly) sorted, O(1) extra space. The best choice for
#' tiny or almost-sorted inputs.
#'
#' @param xs Numeric vector.
#' @return A new sorted numeric vector.
#' @examples
#' insertion_sort(c(3, 1, 2))  # 1 2 3
insertion_sort <- function(xs) {
  a <- as_numeric_vector(xs, "sort input")
  for (i in seq_along(a)[-1]) {
    key <- a[i]
    j <- i - 1L
    # Invariant: a[1..i-1] is sorted; slide `key` left until it fits.
    while (j >= 1L && a[j] > key) {
      a[j + 1L] <- a[j]
      j <- j - 1L
    }
    a[j + 1L] <- key
  }
  a
}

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

#' Heap sort.
#'
#' Builds a max-heap in the vector itself, then repeatedly swaps the maximum
#' to the end and restores the heap on the shrunken prefix. O(n log n) in
#' every case, O(1) extra space, not stable.
#'
#' @param xs Numeric vector.
#' @return A new sorted numeric vector.
#' @examples
#' heap_sort(c(4, 10, 3, 5, 1))  # 1 3 4 5 10
heap_sort <- function(xs) {
  a <- as_numeric_vector(xs, "sort input")
  n <- length(a)

  swap <- function(i, j) {
    tmp <- a[i]
    a[i] <<- a[j]
    a[j] <<- tmp
  }

  # Push a[root] down until both children are smaller (1-based heap:
  # the children of i are 2i and 2i + 1). Only a[1..end] belongs to the heap.
  sift_down <- function(root, end) {
    repeat {
      child <- 2L * root
      if (child > end) return(invisible(NULL))
      if (child + 1L <= end && a[child + 1L] > a[child]) child <- child + 1L
      if (a[root] >= a[child]) return(invisible(NULL))
      swap(root, child)
      root <- child
    }
  }

  if (n > 1L) {
    for (start in (n %/% 2L):1L) sift_down(start, n)  # heapify, O(n)
    for (end in n:2L) {
      swap(1L, end)          # move the current maximum to its final place
      sift_down(1L, end - 1L)
    }
  }
  a
}

#' Counting sort for whole numbers.
#'
#' Counts how often each value occurs, then writes the values back in order.
#' No comparisons, so it beats the O(n log n) bound: O(n + k) time and O(k)
#' space, where k = max - min + 1. Only sensible when k is not much larger
#' than n (ages, scores, small ids).
#'
#' @param xs Numeric vector of whole numbers.
#' @return A new sorted numeric vector.
#' @examples
#' counting_sort(c(3, -1, 3, 0))  # -1 0 3 3
counting_sort <- function(xs) {
  a <- as_numeric_vector(xs, "sort input")
  if (length(a) <= 1L) return(a)
  if (any(a != floor(a))) raise_value_error("counting_sort needs whole numbers")
  low <- min(a)
  counts <- integer(max(a) - low + 1)
  # Shift by `low` so negative values map to valid (1-based) buckets.
  for (x in a) counts[x - low + 1] <- counts[x - low + 1] + 1L
  out <- numeric(length(a))
  k <- 0L
  for (bucket in seq_along(counts)) {
    for (rep in seq_len(counts[bucket])) {
      k <- k + 1L
      out[k] <- bucket - 1 + low
    }
  }
  out
}
