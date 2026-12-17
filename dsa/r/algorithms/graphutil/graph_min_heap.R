# algorithms/graphutil/graph_min_heap.R
#
# A small binary min-heap (priority queue) used by Dijkstra. Base R has no
# heap, so we build one. This is support code, not a lesson: the heap lesson
# is datastructures/heap. The class is called GraphMinHeap (not MinHeap) so
# it can never clash with a class that lesson defines.
#
# Invariant (1-based array heap): for every position 1 < i <= count,
#   keys[parent(i)] <= keys[i], where parent(i) = i %/% 2.
# So the smallest key is always at position 1. Positions after `count` are
# leftovers from earlier pops and are ignored.
#
# Each public method copies the two backing vectors into locals, detaching
# the fields, works on the locals and re-attaches them at the end, so R can
# update them in place (see the performance note in
# datastructures/array/dynamic_array.R).
#
# Author: Animesh Kumar Dubey

#' Binary min-heap of (key, value) pairs.
#'
#' Complexity: `push` and `pop` O(log n); `peek`, `size`, `is_empty` O(1).
#'
#' @examples
#' h <- GraphMinHeap$new()
#' h$push(5, "five"); h$push(1, "one")
#' h$pop()$value  # "one"
GraphMinHeap <- R6::R6Class("GraphMinHeap",
  public = list(
    #' @description Create an empty heap.
    initialize = function() {
      private$keys <- numeric(0)
      private$values <- list()
      private$count <- 0L
    },

    #' @description Add `value` with priority `key`. O(log n).
    #' @param key A single number; smaller means "comes out first".
    #' @param value Any value carried along with the key.
    #' @return NULL, invisibly.
    push = function(key, value) {
      if (!is.numeric(key) || length(key) != 1L || is.na(key)) raise_value_error("key must be a single number")
      keys <- private$keys; values <- private$values
      private$keys <- NULL; private$values <- NULL
      i <- private$count + 1L
      keys[i] <- key              # writing past the end grows the vector
      values[i] <- list(value)
      # Sift up: swap with the parent while the parent is larger.
      while (i > 1L) {
        parent <- i %/% 2L
        if (keys[parent] <= keys[i]) break
        keys[c(i, parent)] <- keys[c(parent, i)]
        values[c(i, parent)] <- values[c(parent, i)]
        i <- parent
      }
      private$keys <- keys; private$values <- values
      private$count <- private$count + 1L
      invisible(NULL)
    },

    #' @description Remove and return the entry with the smallest key. O(log n).
    #' @return `list(key = , value = )`; `tutorial_empty_error` when empty.
    pop = function() {
      if (private$count == 0L) raise_empty_error("pop")
      keys <- private$keys; values <- private$values
      private$keys <- NULL; private$values <- NULL
      n <- private$count
      top <- list(key = keys[1L], value = values[[1L]])
      # Move the last entry to the root, shrink by one, then sift it down.
      keys[1L] <- keys[n]
      values[1L] <- values[n]
      values[n] <- list(NULL)  # let the GC reclaim the moved value's old slot
      n <- n - 1L
      i <- 1L
      repeat {
        smallest <- i
        left <- 2L * i
        right <- left + 1L
        if (left <= n && keys[left] < keys[smallest]) smallest <- left
        if (right <= n && keys[right] < keys[smallest]) smallest <- right
        if (smallest == i) break
        keys[c(i, smallest)] <- keys[c(smallest, i)]
        values[c(i, smallest)] <- values[c(smallest, i)]
        i <- smallest
      }
      private$keys <- keys; private$values <- values
      private$count <- n
      top
    },

    #' @description Smallest entry without removing it. O(1).
    #' @return `list(key = , value = )`; `tutorial_empty_error` when empty.
    peek = function() {
      if (private$count == 0L) raise_empty_error("peek")
      list(key = private$keys[1L], value = private$values[[1L]])
    },

    #' @description Number of entries. O(1).
    #' @return An integer.
    size = function() private$count,

    #' @description Whether the heap is empty. O(1).
    #' @return TRUE or FALSE.
    is_empty = function() private$count == 0L
  ),

  private = list(
    keys = NULL,
    values = NULL,
    count = 0L
  )
)
