# datastructures/array/dynamic_array.R
#
# A growable array ("vector" in C++, "ArrayList" in Java) built by hand on top
# of a fixed-size R list, so the doubling strategy is visible.
#
# Invariants (true between any two public calls):
#   * 0 <= private$count <= private$cap
#   * private$slots has exactly private$cap elements
#   * slots 1..count hold the elements in order; slots after count are unused
#   * capacity starts at 4, doubles when a write would overflow, never shrinks
#
# R performance note (read this once, it applies to Stack, Queue and GraphMinHeap
# too): writing one element of a vector or list that lives in an R6 field,
# as in `private$slots[i] <- list(x)`, makes R copy the WHOLE list, because
# the value is reachable from the object's environment as well as from the
# assignment in progress. That would make every push O(capacity).
# The fix used below is "detach, modify, re-attach":
#     slots <- private$slots; private$slots <- NULL   # now `slots` is the only reference
#     slots[i] <- list(x)                             # so R writes in place: O(1)
#     private$slots <- slots
#
# Author: Animesh Kumar Dubey

#' Dynamic (growable) array with amortised O(1) append.
#'
#' Positions are **0-based** in the public API (see README for why).
#'
#' Complexity: `get`/`set`/`size`/`capacity` O(1); `push` amortised O(1)
#' (a resize copies n elements, but resizes happen only after n/2 cheap
#' pushes); `insert`/`remove` O(n) because later elements shift;
#' `index_of` O(n); `to_list` O(n).
#'
#' @examples
#' arr <- DynamicArray$new()
#' arr$push(10); arr$push(20)
#' arr$insert(0, 5)
#' arr$to_list()   # list(5, 10, 20)
#' arr$capacity()  # 4
DynamicArray <- R6::R6Class("DynamicArray",
  public = list(
    #' @description Create an empty array with capacity 4.
    initialize = function() {
      private$cap <- 4L
      private$slots <- vector("list", private$cap)
      private$count <- 0L
    },

    #' @description Append `x` at the end. Amortised O(1).
    #' @param x Any R value (including NULL).
    #' @return NULL, invisibly (a mutator returns nothing).
    push = function(x) {
      private$ensure_room()
      private$count <- private$count + 1L
      private$write_slot(private$count, x)
      invisible(NULL)
    },

    #' @description Element at 0-based position `i`. O(1).
    #' @param i Position in `[0, size - 1]`; otherwise a `tutorial_index_error`.
    #' @return The stored value.
    get = function(i) {
      i <- check_index(i, private$count)
      private$slots[[i + 1L]]
    },

    #' @description Overwrite the element at 0-based position `i`. O(1).
    #' @param i Position in `[0, size - 1]`.
    #' @param x New value.
    #' @return NULL, invisibly.
    set = function(i, x) {
      i <- check_index(i, private$count)
      private$write_slot(i + 1L, x)
      invisible(NULL)
    },

    #' @description Insert `x` before position `i`, shifting later elements right. O(n).
    #' @param i Position in `[0, size]`; `i == size` appends.
    #' @param x Value to insert.
    #' @return NULL, invisibly.
    insert = function(i, x) {
      # Validate *before* growing so a failed call leaves capacity untouched.
      i <- check_index(i, private$count, upper_inclusive = TRUE)
      private$ensure_room()
      slots <- private$slots
      private$slots <- NULL  # detach so the writes below happen in place
      # Shift right, walking from the back so no element is overwritten
      # before it has been copied.
      pos <- private$count
      while (pos > i) {
        slots[pos + 1L] <- slots[pos]
        pos <- pos - 1L
      }
      slots[i + 1L] <- list(x)
      private$slots <- slots
      private$count <- private$count + 1L
      invisible(NULL)
    },

    #' @description Remove and return the element at position `i`. O(n).
    #' @param i Position in `[0, size - 1]`.
    #' @return The removed value.
    remove = function(i) {
      i <- check_index(i, private$count)
      slots <- private$slots
      private$slots <- NULL  # detach so the writes below happen in place
      removed <- slots[[i + 1L]]
      # Shift left over the gap.
      pos <- i + 1L
      while (pos < private$count) {
        slots[pos] <- slots[pos + 1L]
        pos <- pos + 1L
      }
      # Clear the now-unused slot so the old value can be garbage collected.
      slots[private$count] <- list(NULL)
      private$slots <- slots
      private$count <- private$count - 1L
      removed
    },

    #' @description 0-based position of the first element identical to `x`. O(n).
    #' @param x Value to look for.
    #' @return The position, or -1 when absent.
    index_of = function(x) {
      for (pos in seq_len(private$count)) {
        if (values_equal(private$slots[[pos]], x)) return(pos - 1L)
      }
      -1L
    },

    #' @description Number of stored elements. O(1).
    #' @return An integer.
    size = function() private$count,

    #' @description Length of the backing store. O(1).
    #' @return An integer (4, 8, 16, ...).
    capacity = function() private$cap,

    #' @description Copy of the elements, in order. O(n).
    #' @return A plain R list; changing it does not change the array.
    to_list = function() private$slots[seq_len(private$count)]
  ),

  private = list(
    slots = NULL,
    count = 0L,
    cap = 4L,

    # Store `x` at 1-based list position `pos` in O(1) (detach/re-attach,
    # see the performance note at the top). `slots[pos] <- list(x)` with a
    # single bracket also stores NULL; `slots[[pos]] <- NULL` would DELETE
    # the slot and shift everything after it.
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

    # Double the backing store when it is full. Copying into a fresh list of
    # twice the size is what makes the *average* push O(1): each element is
    # copied at most a constant number of times over its lifetime.
    ensure_room = function() {
      if (private$count < private$cap) return(invisible(NULL))
      bigger <- vector("list", private$cap * 2L)
      bigger[seq_len(private$count)] <- private$slots[seq_len(private$count)]
      private$slots <- bigger
      private$cap <- private$cap * 2L
      invisible(NULL)
    }
  )
)
