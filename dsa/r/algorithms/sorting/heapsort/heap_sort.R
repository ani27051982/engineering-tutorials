# algorithms/sorting/heapsort/heap_sort.R
#
# Heap sort: build a max-heap inside the vector, then move the maximum to
# the end again and again.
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
