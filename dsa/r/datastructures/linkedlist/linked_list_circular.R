# datastructures/linkedlist/linked_list_circular.R
#
# Circular singly linked list that keeps ONLY a tail pointer.
#
# The last node links back to the first, so `tail$next_node` IS the head:
# one pointer gives O(1) access to both ends. Nodes are the same
# environments as in the singly linked list (`new_list_node()` from
# linked_list.R, fields `value` and `next_node`).
#
# Invariants (true between any two public calls):
#   * tail is NULL  <=>  count == 0
#   * a one-node list points to itself: identical(tail$next_node, tail)
#   * following next_node from the head visits exactly `count` nodes before
#     reaching the head again (there is no NULL link anywhere in a non-empty list)
#
# Every loop over the ring is bounded by `count`, never by "until NULL": a
# circular list has no NULL to stop at, so an unbounded loop never ends.
#
# Author: Animesh Kumar Dubey

#' Circular singly linked list with a tail pointer only.
#'
#' Complexity: `push_front`, `push_back`, `pop_front`, `peek_front`,
#' `peek_back`, `size` O(1); `rotate(k)` O(k mod n); `cycle(n)` O(n);
#' `find`, `remove`, `to_list` O(n); `josephus(k)` O(n * k).
#'
#' @examples
#' ring <- CircularLinkedList$new()
#' for (x in 1:5) ring$push_back(x)
#' ring$rotate(2)
#' unlist(ring$to_list())  # 3 4 5 1 2
#' unlist(ring$cycle(7))   # 3 4 5 1 2 3 4
CircularLinkedList <- R6::R6Class("CircularLinkedList",
  public = list(
    #' @description Create an empty ring.
    initialize = function() {
      private$tail <- NULL
      private$count <- 0L
    },

    #' @description Insert `x` before the head (between tail and head). O(1).
    #' @param x Value to insert.
    #' @return NULL, invisibly.
    push_front = function(x) {
      node <- new_list_node(x)
      if (is.null(private$tail)) {
        node$next_node <- node          # a single node is its own successor
        private$tail <- node
      } else {
        node$next_node <- private$tail$next_node
        private$tail$next_node <- node
      }
      private$count <- private$count + 1L
      invisible(NULL)
    },

    #' @description Append `x` after the tail. O(1): insert at the front, then
    #'   move the tail one step forward so the new node is last.
    #' @param x Value to append.
    #' @return NULL, invisibly.
    push_back = function(x) {
      self$push_front(x)
      private$tail <- private$tail$next_node
      invisible(NULL)
    },

    #' @description Remove and return the head value. O(1).
    #' @return The head value; `tutorial_empty_error` when empty.
    pop_front = function() {
      if (private$count == 0L) raise_empty_error("pop_front")
      private$remove_after(private$tail)
    },

    #' @description Head value without removing it. O(1).
    #' @return The head value; `tutorial_empty_error` when empty.
    peek_front = function() {
      if (private$count == 0L) raise_empty_error("peek_front")
      private$tail$next_node$value
    },

    #' @description Tail value without removing it. O(1).
    #' @return The tail value; `tutorial_empty_error` when empty.
    peek_back = function() {
      if (private$count == 0L) raise_empty_error("peek_back")
      private$tail$value
    },

    #' @description Move the head forward `k` steps (the old head goes to the
    #'   back). Only the tail pointer moves: no node is touched. Uses
    #'   `k mod size`, so the cost is O(k mod n), never O(k).
    #' @param k Non-negative whole number of steps; no-op on an empty ring.
    #' @return NULL, invisibly; `tutorial_value_error` when `k < 0`
    #'   (checked even when the ring is empty).
    rotate = function(k) {
      k <- as_whole_count(k, "k")
      if (private$count == 0L) return(invisible(NULL))
      for (step in seq_len(k %% private$count)) private$tail <- private$tail$next_node
      invisible(NULL)
    },

    #' @description The first `n` values met walking from the head, wrapping
    #'   around as often as needed. O(n).
    #' @param n Non-negative whole number of values to return.
    #' @return A plain R list (empty for an empty ring); `tutorial_value_error` when `n < 0`.
    cycle = function(n) {
      n <- as_whole_count(n, "n")
      if (private$count == 0L) return(list())
      out <- vector("list", n)
      node <- private$tail$next_node
      for (pos in seq_len(n)) {
        out[pos] <- list(node$value)
        node <- node$next_node
      }
      out
    },

    #' @description 0-based position (from the head) of the first value equal to `x`. O(n).
    #' @param x Value to look for.
    #' @return Position, or -1 when absent.
    find = function(x) {
      node <- private$tail$next_node
      for (pos in seq_len(private$count)) {
        if (values_equal(node$value, x)) return(pos - 1L)
        node <- node$next_node
      }
      -1L
    },

    #' @description Unlink the first node (counting from the head) equal to `x`. O(n).
    #' @param x Value to remove.
    #' @return TRUE if a node was removed, FALSE if `x` is absent.
    remove = function(x) {
      prev <- private$tail
      for (pos in seq_len(private$count)) {
        if (values_equal(prev$next_node$value, x)) {
          private$remove_after(prev)
          return(TRUE)
        }
        prev <- prev$next_node
      }
      FALSE
    },

    #' @description Josephus problem: starting at the head (which counts as 1),
    #'   remove every k-th node, restarting the count at the node after each
    #'   removed one, until the ring is empty. O(n * k).
    #' @param k Positive whole number.
    #' @return Values in elimination order (a plain R list); the ring is EMPTY
    #'   afterwards. `tutorial_value_error` when `k < 1` (checked even when empty).
    josephus = function(k) {
      k <- as_whole_count(k, "k")
      if (k < 1) raise_value_error("k must be at least 1")
      out <- vector("list", private$count)
      pos <- 1L
      prev <- private$tail                  # the node BEFORE the one counted as 1
      while (private$count > 0L) {
        for (step in seq_len(k - 1)) prev <- prev$next_node
        out[pos] <- list(private$remove_after(prev))
        pos <- pos + 1L
      }
      out
    },

    #' @description Number of nodes. O(1).
    #' @return An integer.
    size = function() private$count,

    #' @description Values from the head, once round the ring. O(n).
    #' @return A plain R list.
    to_list = function() self$cycle(private$count)
  ),

  private = list(
    tail = NULL,
    count = 0L,

    # Unlink the node after `prev` and return its value. O(1).
    # Removing the tail makes `prev` the new tail; removing the last node
    # empties the ring (tail <- NULL), otherwise peek_back/push_back would
    # keep using a node that is no longer in the ring.
    remove_after = function(prev) {
      victim <- prev$next_node
      if (identical(victim, prev)) {
        private$tail <- NULL
      } else {
        prev$next_node <- victim$next_node
        if (identical(victim, private$tail)) private$tail <- prev
      }
      victim$next_node <- NULL
      private$count <- private$count - 1L
      victim$value
    }
  )
)
