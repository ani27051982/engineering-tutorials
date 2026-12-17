# datastructures/linkedlist/linked_list_doubly.R
#
# Doubly linked list: every node knows both neighbours, so the list can be
# walked and edited from either end.
#
# Nodes are environments (reference semantics, see linked_list.R) with three
# fields: `value`, `prev_node` and `next_node` (`next` is reserved in R).
#
# Invariants (true between any two public calls):
#   * head is NULL  <=>  tail is NULL  <=>  count == 0
#   * head$prev_node and tail$next_node are NULL
#   * for every node n with a successor: identical(n$next_node$prev_node, n)
#   * walking next_node from head and prev_node from tail both visit `count` nodes
#
# The price of the extra link: every structural change must update TWO
# pointers per neighbour. Forgetting one of them is invisible to to_list()
# (which only follows next_node) but shows up in to_list_reverse(); that is
# why the fixtures and the regression tests check both directions.
#
# Author: Animesh Kumar Dubey

#' Create one doubly linked node.
#'
#' @param value Value stored in the node.
#' @return An environment with fields `value`, `prev_node`, `next_node` (both links NULL).
#' @keywords internal
ds_new_doubly_node <- function(value) {
  node <- new.env(parent = emptyenv())
  node$value <- value
  node$prev_node <- NULL
  node$next_node <- NULL
  node
}

#' Doubly linked list with O(1) operations at both ends.
#'
#' Complexity: `push_front`, `push_back`, `pop_front`, `pop_back`,
#' `peek_front`, `peek_back`, `size` O(1); `get`, `insert`, `remove_at`
#' O(min(i, n - i)) because the walk starts from the nearer end; `find`,
#' `remove`, `reverse`, `to_list`, `to_list_reverse` O(n).
#'
#' @examples
#' lst <- DoublyLinkedList$new()
#' lst$push_back(1); lst$push_back(3); lst$insert(1, 2)
#' lst$to_list()          # list(1, 2, 3)
#' lst$to_list_reverse()  # list(3, 2, 1)
#' lst$pop_back()         # 3
DoublyLinkedList <- R6::R6Class("DoublyLinkedList",
  public = list(
    #' @description Create an empty list.
    initialize = function() {
      private$head <- NULL
      private$tail <- NULL
      private$count <- 0L
    },

    #' @description Insert `x` before the head. O(1).
    #' @param x Value to insert.
    #' @return NULL, invisibly.
    push_front = function(x) {
      node <- ds_new_doubly_node(x)
      if (is.null(private$head)) {
        private$tail <- node
      } else {
        node$next_node <- private$head
        private$head$prev_node <- node
      }
      private$head <- node
      private$count <- private$count + 1L
      invisible(NULL)
    },

    #' @description Append `x` after the tail. O(1).
    #' @param x Value to append.
    #' @return NULL, invisibly.
    push_back = function(x) {
      node <- ds_new_doubly_node(x)
      if (is.null(private$tail)) {
        private$head <- node
      } else {
        node$prev_node <- private$tail
        private$tail$next_node <- node
      }
      private$tail <- node
      private$count <- private$count + 1L
      invisible(NULL)
    },

    #' @description Remove and return the first value. O(1).
    #' @return The head value; `tutorial_empty_error` when empty.
    pop_front = function() {
      if (private$count == 0L) raise_empty_error("pop_front")
      private$unlink(private$head)
    },

    #' @description Remove and return the last value. O(1): the tail knows its predecessor.
    #' @return The tail value; `tutorial_empty_error` when empty.
    pop_back = function() {
      if (private$count == 0L) raise_empty_error("pop_back")
      private$unlink(private$tail)
    },

    #' @description First value without removing it. O(1).
    #' @return The head value; `tutorial_empty_error` when empty.
    peek_front = function() {
      if (private$count == 0L) raise_empty_error("peek_front")
      private$head$value
    },

    #' @description Last value without removing it. O(1).
    #' @return The tail value; `tutorial_empty_error` when empty.
    peek_back = function() {
      if (private$count == 0L) raise_empty_error("peek_back")
      private$tail$value
    },

    #' @description Value at 0-based position `i`. O(min(i, n - i)).
    #' @param i Position in `[0, size - 1]`.
    #' @return The value; `tutorial_index_error` when out of range.
    get = function(i) {
      i <- check_index(i, private$count)
      private$node_at(i)$value
    },

    #' @description Insert `x` so that afterwards `get(i) == x`. O(min(i, n - i)).
    #' @param i Position in `[0, size]`; `i == size` appends.
    #' @param x Value to insert.
    #' @return NULL, invisibly; `tutorial_index_error` when out of range.
    insert = function(i, x) {
      i <- check_index(i, private$count, upper_inclusive = TRUE)
      if (i == 0L) return(self$push_front(x))
      if (i == private$count) return(self$push_back(x))
      after <- private$node_at(i)       # the node that will follow the new one
      before <- after$prev_node
      node <- ds_new_doubly_node(x)
      node$prev_node <- before
      node$next_node <- after
      before$next_node <- node
      after$prev_node <- node            # the back link that is easy to forget
      private$count <- private$count + 1L
      invisible(NULL)
    },

    #' @description Remove and return the value at position `i`. O(min(i, n - i)).
    #' @param i Position in `[0, size - 1]`.
    #' @return The removed value; `tutorial_index_error` when out of range.
    remove_at = function(i) {
      i <- check_index(i, private$count)
      private$unlink(private$node_at(i))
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
    #' @return TRUE if a node was removed, FALSE if `x` is absent.
    remove = function(x) {
      node <- private$head
      while (!is.null(node)) {
        if (values_equal(node$value, x)) {
          private$unlink(node)
          return(TRUE)
        }
        node <- node$next_node
      }
      FALSE
    },

    #' @description Reverse in place: swap `prev_node`/`next_node` of every node, then swap head and tail. O(n).
    #' @return NULL, invisibly.
    reverse = function() {
      node <- private$head
      while (!is.null(node)) {
        following <- node$next_node
        node$next_node <- node$prev_node
        node$prev_node <- following
        node <- following
      }
      old_head <- private$head
      private$head <- private$tail
      private$tail <- old_head
      invisible(NULL)
    },

    #' @description Number of nodes. O(1).
    #' @return An integer.
    size = function() private$count,

    #' @description Values from head to tail, following `next_node`. O(n).
    #' @return A plain R list.
    to_list = function() private$collect(private$head, "next_node"),

    #' @description Values from tail to head, following `prev_node`. O(n).
    #'   Checks the back links, which `to_list` never reads.
    #' @return A plain R list.
    to_list_reverse = function() private$collect(private$tail, "prev_node")
  ),

  private = list(
    head = NULL,
    tail = NULL,
    count = 0L,

    # Node at 0-based position i (already validated). Walks from whichever
    # end is nearer, so the cost is O(min(i, n - i)).
    node_at = function(i) {
      if (i < private$count %/% 2L) {
        node <- private$head
        for (k in seq_len(i)) node <- node$next_node
      } else {
        node <- private$tail
        for (k in seq_len(private$count - 1L - i)) node <- node$prev_node
      }
      node
    },

    # Detach `node` from the list and return its value. O(1).
    # Each neighbour (or the head/tail pointer standing in for a missing
    # neighbour) gets exactly one update, so popping the only node clears
    # BOTH head and tail.
    unlink = function(node) {
      before <- node$prev_node
      after <- node$next_node
      if (is.null(before)) private$head <- after else before$next_node <- after
      if (is.null(after)) private$tail <- before else after$prev_node <- before
      node$prev_node <- NULL
      node$next_node <- NULL
      private$count <- private$count - 1L
      node$value
    },

    # Values met when following `link` from `start`.
    collect = function(start, link) {
      out <- vector("list", private$count)
      node <- start
      pos <- 1L
      while (!is.null(node)) {
        out[pos] <- list(node$value)
        node <- node[[link]]
        pos <- pos + 1L
      }
      out
    }
  )
)
