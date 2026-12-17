# datastructures/queue/queue.R
#
# FIFO queue on a circular buffer: a fixed-size list, the index of the front
# element (`head`) and the number of elements (`count`).
#
# Invariants (positions are 1-based inside this file because they index an
# R list directly):
#   * 0 <= count <= length(slots)
#   * the queue's elements, front to back, live at
#     head, head+1, ..., head+count-1, each taken modulo length(slots)
#   * when the buffer is full and we enqueue, it doubles and is *unrolled*:
#     the wrapped segment is copied into order starting at position 1.
#     Copying the raw list instead would leave the back half of the queue in
#     front of the front half (the "wrap then grow" bug, see regression tests).
#
# Writes use "detach, modify, re-attach" so R updates the list in place;
# see the performance note in datastructures/array/dynamic_array.R.
#
# Author: Animesh Kumar Dubey

#' First-in, first-out queue backed by a circular buffer.
#'
#' Complexity: `enqueue` amortised O(1) (doubling); `dequeue`, `peek`,
#' `size`, `is_empty` O(1). No element is ever shifted, unlike removing the
#' first element of an R vector, which is O(n).
#'
#' @examples
#' q <- Queue$new()
#' q$enqueue("a"); q$enqueue("b")
#' q$dequeue()  # "a"
#' q$size()     # 1
Queue <- R6::R6Class("Queue",
  public = list(
    #' @description Create an empty queue with room for 4 elements.
    #' @param initial_capacity Starting buffer size (a positive whole number).
    initialize = function(initial_capacity = 4L) {
      if (!is.numeric(initial_capacity) || length(initial_capacity) != 1L || initial_capacity < 1) {
        raise_value_error("initial_capacity must be a positive whole number")
      }
      private$slots <- vector("list", as.integer(initial_capacity))
      private$head <- 1L
      private$count <- 0L
    },

    #' @description Add `x` at the back. Amortised O(1).
    #' @param x Any value.
    #' @return NULL, invisibly.
    enqueue = function(x) {
      if (private$count == length(private$slots)) private$grow()
      private$write_slot(private$position(private$count), x)
      private$count <- private$count + 1L
      invisible(NULL)
    },

    #' @description Remove and return the front value. O(1).
    #' @return The front value; `tutorial_empty_error` when empty.
    dequeue = function() {
      if (private$count == 0L) raise_empty_error("dequeue")
      value <- private$slots[[private$head]]
      private$write_slot(private$head, NULL)  # let the GC reclaim it
      private$head <- private$position(1L)  # advance with wrap-around
      private$count <- private$count - 1L
      value
    },

    #' @description Front value without removing it. O(1).
    #' @return The front value; `tutorial_empty_error` when empty.
    peek = function() {
      if (private$count == 0L) raise_empty_error("peek")
      private$slots[[private$head]]
    },

    #' @description Number of queued values. O(1).
    #' @return An integer.
    size = function() private$count,

    #' @description Whether the queue is empty. O(1).
    #' @return TRUE or FALSE.
    is_empty = function() private$count == 0L,

    #' @description Values from front to back (a copy, for inspection and tests). O(n).
    #' @return A plain R list.
    to_list = function() {
      out <- vector("list", private$count)
      for (k in seq_len(private$count)) out[k] <- private$slots[private$position(k - 1L)]
      out
    }
  ),

  private = list(
    slots = NULL,
    head = 1L,
    count = 0L,

    # O(1) single-slot write (single bracket so NULL is stored, not deleted).
    write_slot = function(pos, x) {
      # force() first: arguments are evaluated lazily, and `pos` may be an
      # expression such as private$position(...) that reads private$slots,
      # which is NULL while detached.
      force(pos)
      force(x)
      slots <- private$slots
      private$slots <- NULL
      slots[pos] <- list(x)
      private$slots <- slots
    },

    # 1-based list position of the element `offset` places behind the front.
    # `%%` keeps the index inside the buffer: this *is* the circle.
    position = function(offset) {
      ((private$head - 1L + offset) %% length(private$slots)) + 1L
    },

    # Double the buffer and unroll the (possibly wrapped) contents so the
    # front ends up at position 1 again.
    grow = function() {
      bigger <- vector("list", 2L * length(private$slots))
      for (k in seq_len(private$count)) bigger[k] <- private$slots[private$position(k - 1L)]
      private$slots <- bigger
      private$head <- 1L
    }
  )
)
