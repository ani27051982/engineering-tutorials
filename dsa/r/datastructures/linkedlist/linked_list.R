# datastructures/linkedlist/linked_list.R
#
# Singly linked list with head and tail pointers.
#
# R has no pointers, but environments are passed by reference, so a node is a
# tiny environment with two fields: `value` and `next_node` (`next` is a
# reserved word in R). Changing `node$next_node` is visible through every
# reference to that node, exactly like a pointer write in C or Java.
#
# Invariants (true between any two public calls):
#   * head is NULL  <=>  tail is NULL  <=>  count == 0
#   * tail$next_node is always NULL
#   * following next_node from head visits exactly `count` nodes, ending at tail
#
# Author: Animesh Kumar Dubey

#' Create one list node.
#'
#' @param value Value stored in the node.
#' @param next_node The following node, or NULL for the last node.
#' @return An environment with fields `value` and `next_node`.
#' @keywords internal
new_list_node <- function(value, next_node = NULL) {
  node <- new.env(parent = emptyenv())
  node$value <- value
  node$next_node <- next_node
  node
}

#' Singly linked list with O(1) operations at both ends (except pop_back).
#'
#' Complexity: `push_front`, `push_back`, `pop_front`, `peek_front`, `size`
#' O(1); `pop_back` O(n) because a singly linked list cannot step backwards
#' to find the new tail; `find`, `remove`, `reverse`, `to_list` O(n).
#'
#' @examples
#' lst <- LinkedList$new()
#' lst$push_back(2); lst$push_front(1); lst$push_back(3)
#' lst$reverse()
#' lst$to_list()  # list(3, 2, 1)
LinkedList <- R6::R6Class("LinkedList",
  public = list(
    #' @description Create an empty list.
    initialize = function() {
      private$head <- NULL
      private$tail <- NULL
      private$count <- 0L
    },

    #' @description Insert `x` before the current head. O(1).
    #' @param x Value to insert.
    #' @return NULL, invisibly.
    push_front = function(x) {
      private$head <- new_list_node(x, private$head)
      if (is.null(private$tail)) private$tail <- private$head  # first node is both ends
      private$count <- private$count + 1L
      invisible(NULL)
    },

    #' @description Append `x` after the current tail. O(1) thanks to the tail pointer.
    #' @param x Value to append.
    #' @return NULL, invisibly.
    push_back = function(x) {
      node <- new_list_node(x)
      if (is.null(private$tail)) {
        private$head <- node
      } else {
        private$tail$next_node <- node
      }
      private$tail <- node
      private$count <- private$count + 1L
      invisible(NULL)
    },

    #' @description Remove and return the first value. O(1).
    #' @return The old head value; `tutorial_empty_error` when empty.
    pop_front = function() {
      if (private$count == 0L) raise_empty_error("pop_front")
      node <- private$head
      private$head <- node$next_node
      # Forgetting this line is the classic bug: tail would keep pointing at
      # a node that is no longer in the list.
      if (is.null(private$head)) private$tail <- NULL
      private$count <- private$count - 1L
      node$value
    },

    #' @description Remove and return the last value. O(n).
    #' @return The old tail value; `tutorial_empty_error` when empty.
    pop_back = function() {
      if (private$count == 0L) raise_empty_error("pop_back")
      value <- private$tail$value
      if (private$count == 1L) {
        private$head <- NULL
        private$tail <- NULL
      } else {
        # Walk to the node just before the tail: the price of single links.
        prev <- private$head
        while (!identical(prev$next_node, private$tail)) prev <- prev$next_node
        prev$next_node <- NULL
        private$tail <- prev
      }
      private$count <- private$count - 1L
      value
    },

    #' @description First value without removing it. O(1).
    #' @return The head value; `tutorial_empty_error` when empty.
    peek_front = function() {
      if (private$count == 0L) raise_empty_error("peek_front")
      private$head$value
    },

    #' @description 0-based position of the first node equal to `x`. O(n).
    #' @param x Value to look for.
    #' @return Position, or -1 when absent.
    find = function(x) {
      node <- private$head
      pos <- 0L
      while (!is.null(node)) {
        if (values_equal(node$value, x)) return(pos)
        node <- node$next_node
        pos <- pos + 1L
      }
      -1L
    },

    #' @description Unlink the first node equal to `x`. O(n).
    #' @param x Value to remove.
    #' @return TRUE if a node was removed, FALSE otherwise.
    remove = function(x) {
      prev <- NULL
      node <- private$head
      while (!is.null(node)) {
        if (values_equal(node$value, x)) {
          if (is.null(prev)) {
            private$head <- node$next_node
          } else {
            prev$next_node <- node$next_node
          }
          # Removing the last node moves the tail back to `prev` (or NULL).
          if (identical(node, private$tail)) private$tail <- prev
          private$count <- private$count - 1L
          return(TRUE)
        }
        prev <- node
        node <- node$next_node
      }
      FALSE
    },

    #' @description Reverse the list in place by flipping every `next_node` pointer. O(n), O(1) extra space.
    #' @return NULL, invisibly.
    reverse = function() {
      prev <- NULL
      node <- private$head
      private$tail <- private$head  # the old head becomes the new tail
      while (!is.null(node)) {
        following <- node$next_node  # save before we overwrite the link
        node$next_node <- prev
        prev <- node
        node <- following
      }
      private$head <- prev
      invisible(NULL)
    },

    #' @description Number of nodes. O(1) because we keep a counter.
    #' @return An integer.
    size = function() private$count,

    #' @description Values from head to tail. O(n).
    #' @return A plain R list.
    to_list = function() {
      out <- vector("list", private$count)
      node <- private$head
      pos <- 1L
      while (!is.null(node)) {
        out[pos] <- list(node$value)
        node <- node$next_node
        pos <- pos + 1L
      }
      out
    }
  ),

  private = list(
    head = NULL,
    tail = NULL,
    count = 0L
  )
)
