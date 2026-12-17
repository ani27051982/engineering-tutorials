# datastructures/stack/stack.R
#
# LIFO stack backed by an R list that doubles when full.
#
# Invariants: 0 <= count <= length(slots); the top of the stack is
# slots[[count]]; slots after `count` are unused (NULL).
#
# Writes use "detach, modify, re-attach" so R updates the list in place;
# see the performance note in datastructures/array/dynamic_array.R.
#
# Author: Animesh Kumar Dubey

#' Last-in, first-out stack.
#'
#' Complexity: `push` amortised O(1) (doubling); `pop`, `peek`, `size`,
#' `is_empty` O(1).
#'
#' @examples
#' s <- Stack$new()
#' s$push(1); s$push(2)
#' s$pop()   # 2
#' s$peek()  # 1
Stack <- R6::R6Class("Stack",
  public = list(
    #' @description Create an empty stack.
    initialize = function() {
      private$slots <- vector("list", 4L)
      private$count <- 0L
    },

    #' @description Put `x` on top. Amortised O(1).
    #' @param x Any value.
    #' @return NULL, invisibly.
    push = function(x) {
      if (private$count == length(private$slots)) {
        # Doubling (not +1) keeps the total copying cost linear overall.
        bigger <- vector("list", 2L * length(private$slots))
        bigger[seq_len(private$count)] <- private$slots
        private$slots <- bigger
      }
      private$count <- private$count + 1L
      private$write_slot(private$count, x)
      invisible(NULL)
    },

    #' @description Remove and return the top value. O(1).
    #' @return The top value; `tutorial_empty_error` when empty.
    pop = function() {
      if (private$count == 0L) raise_empty_error("pop")
      value <- private$slots[[private$count]]
      private$write_slot(private$count, NULL)  # let the GC reclaim it
      private$count <- private$count - 1L
      value
    },

    #' @description Top value without removing it. O(1).
    #' @return The top value; `tutorial_empty_error` when empty.
    peek = function() {
      if (private$count == 0L) raise_empty_error("peek")
      private$slots[[private$count]]
    },

    #' @description Number of values. O(1).
    #' @return An integer.
    size = function() private$count,

    #' @description Whether the stack holds no values. O(1).
    #' @return TRUE or FALSE.
    is_empty = function() private$count == 0L
  ),

  private = list(
    slots = NULL,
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
    }
  )
)
