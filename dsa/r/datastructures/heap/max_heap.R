# datastructures/heap/max_heap.R
#
# Binary max-heap of numbers: the root is always the LARGEST value.
# All the work is done by BinaryHeap (binary_heap.R, which sorts before this
# file, as R6 inheritance requires); this class only fixes the comparison.
#
# Author: Animesh Kumar Dubey

#' Binary max-heap of numbers.
#'
#' Complexity: `push`, `pop` O(log n); `peek`, `size`, `is_empty` O(1);
#' `heapify` O(n); `drain` O(n log n).
#'
#' @examples
#' h <- MaxHeap$new()
#' h$heapify(c(3, 9, 1, 7))
#' h$pop()               # 9
#' unlist(h$drain())     # 7 3 1
MaxHeap <- R6::R6Class("MaxHeap",
  inherit = BinaryHeap,
  public = list(
    #' @description Create an empty max-heap.
    initialize = function() super$initialize(function(a, b) a > b)
  ),
  private = list(
    check_item = function(x) ds_heap_check_number(x)
  )
)
