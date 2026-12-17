# datastructures/heap/min_heap.R
#
# Binary min-heap of numbers: the root is always the SMALLEST value.
# All the work is done by BinaryHeap (binary_heap.R, which sorts before this
# file, as R6 inheritance requires); this class only fixes the comparison.
#
# Author: Animesh Kumar Dubey

#' Check that a heap item is a single number (not NA).
#'
#' @param x Candidate item.
#' @return `x` as a double; `tutorial_value_error` otherwise.
ds_heap_check_number <- function(x) {
  if (!is.numeric(x) || length(x) != 1L || is.na(x)) raise_value_error("heap items must be single numbers")
  as.numeric(x)
}

#' Binary min-heap of numbers.
#'
#' Complexity: `push`, `pop` O(log n); `peek`, `size`, `is_empty` O(1);
#' `heapify` O(n); `drain` O(n log n) (the values come out sorted ascending:
#' that is heap sort).
#'
#' @examples
#' h <- MinHeap$new()
#' for (x in c(5, 2, 8)) h$push(x)
#' h$peek()              # 2
#' unlist(h$drain())     # 2 5 8
MinHeap <- R6::R6Class("MinHeap",
  inherit = BinaryHeap,
  public = list(
    #' @description Create an empty min-heap.
    initialize = function() super$initialize(function(a, b) a < b)
  ),
  private = list(
    check_item = function(x) ds_heap_check_number(x)
  )
)
