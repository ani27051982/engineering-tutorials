# datastructures/queue/deque.R
#
# Double-ended queue (deque) on a circular buffer: push and pop at BOTH ends
# in O(1). Same idea as the FIFO Queue in queue.R, with one more move: the
# front can also step BACKWARDS.
#
# State: a list of `capacity` slots, `head` (position of the front element)
# and `count`. Positions are 0-based offsets in the comments and 1-based
# only at the moment we index the R list.
#
# Invariants (between any two public calls):
#   * 0 <= count <= capacity; capacity starts at 4 and only ever doubles
#   * element i (0-based from the front) lives at slot (head + i) mod capacity
#   * the back element is therefore at (head + count - 1) mod capacity
#
# Two details that are easy to get wrong:
#   * push_front moves head to (head - 1) mod capacity. That needs FLOORED
#     modulo, so 0 - 1 wraps to capacity - 1. R's %% is floored (-1 %% 4 is 3);
#     C, Java, JavaScript and Go's % would give -1 here.
#   * growing must unroll the ring into logical order (front at slot 0);
#     copying the raw list keeps a wrapped back half in front of the front half.
#
# Writes use "detach, modify, re-attach" so R updates the list in place; see
# the performance note in datastructures/array/dynamic_array.R.
#
# Author: Animesh Kumar Dubey

#' Double-ended queue backed by a growable circular buffer.
#'
#' Complexity: `push_front`, `push_back` amortised O(1) (a push that finds
#' the buffer full doubles it in O(n)); `pop_front`, `pop_back`,
#' `peek_front`, `peek_back`, `get`, `size`, `is_empty`, `capacity` O(1);
#' `to_list` O(n). Capacity starts at 4 and never shrinks.
#'
#' @examples
#' d <- Deque$new()
#' d$push_back(2); d$push_front(1); d$push_back(3)
#' unlist(d$to_list())  # 1 2 3
#' d$pop_back()         # 3
#' d$pop_front()        # 1
Deque <- R6::R6Class("Deque",
  public = list(
    #' @description Create an empty deque with capacity 4.
    initialize = function() {
      private$slots <- vector("list", 4L)
      private$head <- 0L
      private$count <- 0L
    },

    #' @description Add `x` at the front. Amortised O(1).
    #' @param x Any value.
    #' @return NULL, invisibly.
    push_front = function(x) {
      if (private$count == length(private$slots)) private$grow()
      # Floored modulo: from slot 0 the front steps back to the last slot.
      private$head <- (private$head - 1L) %% length(private$slots)
      private$write_slot(private$head, x)
      private$count <- private$count + 1L
      invisible(NULL)
    },

    #' @description Add `x` at the back. Amortised O(1).
    #' @param x Any value.
    #' @return NULL, invisibly.
    push_back = function(x) {
      if (private$count == length(private$slots)) private$grow()
      private$write_slot(private$slot_of(private$count), x)
      private$count <- private$count + 1L
      invisible(NULL)
    },

    #' @description Remove and return the front value. O(1).
    #' @return The front value; `tutorial_empty_error` when empty.
    pop_front = function() {
      if (private$count == 0L) raise_empty_error("pop_front")
      value <- private$slots[[private$head + 1L]]
      private$write_slot(private$head, NULL)  # let the GC reclaim it
      private$head <- (private$head + 1L) %% length(private$slots)
      private$count <- private$count - 1L
      value
    },

    #' @description Remove and return the back value. O(1).
    #' @return The back value; `tutorial_empty_error` when empty.
    pop_back = function() {
      if (private$count == 0L) raise_empty_error("pop_back")
      slot <- private$slot_of(private$count - 1L)  # head + size - 1, not head + size
      value <- private$slots[[slot + 1L]]
      private$write_slot(slot, NULL)
      private$count <- private$count - 1L
      value
    },

    #' @description Front value without removing it. O(1).
    #' @return The front value; `tutorial_empty_error` when empty.
    peek_front = function() {
      if (private$count == 0L) raise_empty_error("peek_front")
      private$slots[[private$head + 1L]]
    },

    #' @description Back value without removing it. O(1).
    #' @return The back value; `tutorial_empty_error` when empty.
    peek_back = function() {
      if (private$count == 0L) raise_empty_error("peek_back")
      private$slots[[private$slot_of(private$count - 1L) + 1L]]
    },

    #' @description The i-th value from the front (0-based). O(1).
    #' @param i Position in `[0, size - 1]`.
    #' @return The value; `tutorial_index_error` when out of range.
    get = function(i) {
      i <- check_index(i, private$count)
      private$slots[[private$slot_of(i) + 1L]]
    },

    #' @description Number of stored values. O(1).
    #' @return An integer.
    size = function() private$count,

    #' @description Whether the deque is empty. O(1).
    #' @return TRUE or FALSE.
    is_empty = function() private$count == 0L,

    #' @description Number of slots in the buffer (4, 8, 16, ...). O(1).
    #' @return An integer.
    capacity = function() length(private$slots),

    #' @description Values from front to back. O(n).
    #' @return A plain R list.
    to_list = function() {
      out <- vector("list", private$count)
      for (i in seq_len(private$count)) out[i] <- private$slots[private$slot_of(i - 1L) + 1L]
      out
    }
  ),

  private = list(
    slots = NULL,
    head = 0L,
    count = 0L,

    # 0-based slot of the element `offset` places behind the front.
    slot_of = function(offset) (private$head + offset) %% length(private$slots),

    # O(1) write of 0-based `slot` (single bracket so NULL is stored, not deleted).
    write_slot = function(slot, x) {
      force(slot)
      force(x)
      slots <- private$slots
      private$slots <- NULL
      slots[slot + 1L] <- list(x)
      private$slots <- slots
    },

    # Double the buffer and unroll the ring: the front goes to slot 0.
    grow = function() {
      bigger <- vector("list", 2L * length(private$slots))
      for (i in seq_len(private$count)) bigger[i] <- private$slots[private$slot_of(i - 1L) + 1L]
      private$slots <- bigger
      private$head <- 0L
    }
  )
)
