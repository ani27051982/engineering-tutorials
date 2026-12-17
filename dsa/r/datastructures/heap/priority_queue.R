# datastructures/heap/priority_queue.R
#
# Min-priority queue of (priority, value) pairs that is FIFO among equal
# priorities ("stable").
#
# A binary heap alone is not stable: sifting moves items past each other, so
# ten items with priority 1 come out in a scrambled order. The fix is to
# order entries by the PAIR (priority, sequence number), where the sequence
# number is a per-queue counter incremented on every push and never reset.
# No two entries tie any more, and among equal priorities the earlier push
# has the smaller sequence number, so it comes out first.
#
# Built by composition: a BinaryHeap (binary_heap.R) of entries
# list(priority, seq, value) with that lexicographic comparison.
#
# Author: Animesh Kumar Dubey

#' Stable min-priority queue (smallest priority first, FIFO among equals).
#'
#' Complexity: `push`, `pop` O(log n); `peek`, `size`, `is_empty` O(1);
#' `drain` O(n log n).
#'
#' @examples
#' pq <- PriorityQueue$new()
#' pq$push(2, "write"); pq$push(1, "plan"); pq$push(2, "test")
#' pq$pop()     # list(1, "plan")
#' pq$drain()   # list(list(2, "write"), list(2, "test"))
PriorityQueue <- R6::R6Class("PriorityQueue",
  public = list(
    #' @description Create an empty queue.
    initialize = function() {
      private$heap <- BinaryHeap$new(function(a, b) {
        a$priority < b$priority || (a$priority == b$priority && a$seq < b$seq)
      })
      private$next_seq <- 0
    },

    #' @description Add `value` with the given priority. O(log n).
    #' @param priority A single number (smaller comes out first).
    #' @param value Any value.
    #' @return NULL, invisibly.
    push = function(priority, value) {
      priority <- ds_heap_check_number(priority)
      private$heap$push(list(priority = priority, seq = private$next_seq, value = value))
      private$next_seq <- private$next_seq + 1
      invisible(NULL)
    },

    #' @description Remove and return the entry with the smallest priority
    #'   (the earliest pushed among equals). O(log n).
    #' @return `list(priority, value)`; `tutorial_empty_error` when empty.
    pop = function() {
      if (private$heap$is_empty()) raise_empty_error("pop")
      private$as_pair(private$heap$pop())
    },

    #' @description The entry `pop()` would return, without removing it. O(1).
    #' @return `list(priority, value)`; `tutorial_empty_error` when empty.
    peek = function() {
      if (private$heap$is_empty()) raise_empty_error("peek")
      private$as_pair(private$heap$peek())
    },

    #' @description Pop everything, in pop order. O(n log n).
    #' @return A list of `list(priority, value)` pairs.
    drain = function() lapply(private$heap$drain(), private$as_pair),

    #' @description Number of entries. O(1).
    #' @return An integer.
    size = function() private$heap$size(),

    #' @description Whether the queue is empty. O(1).
    #' @return TRUE or FALSE.
    is_empty = function() private$heap$is_empty()
  ),

  private = list(
    heap = NULL,
    next_seq = 0,

    # The public shape hides the sequence number.
    as_pair = function(entry) list(entry$priority, entry$value)
  )
)
