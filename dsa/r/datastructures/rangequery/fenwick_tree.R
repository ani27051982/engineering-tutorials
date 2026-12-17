# datastructures/rangequery/fenwick_tree.R
#
# Fenwick tree (binary indexed tree): prefix sums and point updates in
# O(log n) with a single array of n numbers.
#
# Indexing is 1-based INSIDE the tree (the natural fit for R): tree[i] holds
# the sum of the `lowbit(i)` elements ending at position i, where
# lowbit(i) = i & -i is the value of i's lowest set bit (lowbit(12) = 4, so
# tree[12] = a[9] + a[10] + a[11] + a[12] in 1-based terms).
#   prefix(i):   add tree[i], then drop the lowest bit (i - lowbit(i)) until 0
#   add(i, d):   add d to tree[i], then i + lowbit(i) until past n
# Both loops run O(log n) times because each step clears or carries one bit.
# R's bitwAnd() works on 32-bit integers, which is plenty for an index.
#
# `values` keeps a copy of the plain array, so get() is O(1) and update()
# (assignment) can be done as add(i, value - a[i]).
#
# The public API is 0-based like every lesson here: prefix_sum(i) is
# a[0] + ... + a[i], INCLUSIVE of i.
#
# Author: Animesh Kumar Dubey

#' Lowest set bit of a positive integer: `i & -i`.
#'
#' @param i A positive whole number (below 2^31).
#' @return An integer.
ds_lowbit <- function(i) bitwAnd(as.integer(i), -as.integer(i))

#' Fenwick tree with prefix sums, range sums and point updates.
#'
#' Complexity: construction O(n) (each node passes its total to its parent
#' once); `prefix_sum`, `range_sum`, `add`, `update` O(log n); `get`, `size`
#' O(1); `to_list` O(n); space O(n).
#'
#' @examples
#' ft <- FenwickTree$new(c(3, 2, -1, 6))
#' ft$prefix_sum(2)     # 4 (3 + 2 - 1, index 2 included)
#' ft$add(1, 10)        # a[1] is now 12
#' ft$range_sum(1, 3)   # 17
FenwickTree <- R6::R6Class("FenwickTree",
  public = list(
    #' @description Build in O(n): copy the values, then let every node pass
    #'   its total on to the next node that covers it (i + lowbit(i)).
    #' @param values A numeric vector or list of numbers (may be empty).
    initialize = function(values = numeric(0)) {
      private$values <- as_numeric_vector(values, "fenwick tree values")
      n <- length(private$values)
      tree <- private$values
      for (i in seq_len(n)) {
        up <- i + ds_lowbit(i)
        if (up <= n) tree[up] <- tree[up] + tree[i]
      }
      private$tree <- tree
    },

    #' @description a[0] + ... + a[i], with i INCLUDED. O(log n).
    #' @param i 0-based index.
    #' @return A number; `tutorial_index_error` for a bad index.
    prefix_sum = function(i) {
      i <- check_index(i, length(private$values))
      private$prefix(i + 1L)
    },

    #' @description a[l] + ... + a[r] = prefix(r) - prefix(l - 1). O(log n).
    #' @param l,r 0-based bounds with `0 <= l <= r < n`.
    #' @return A number; `tutorial_index_error` for a bad range.
    range_sum = function(l, r) {
      ds_range_check(l, r, length(private$values))
      private$prefix(r + 1) - private$prefix(l)
    },

    #' @description a[i] += delta. O(log n).
    #' @param i 0-based index.
    #' @param delta A single number.
    #' @return NULL, invisibly; `tutorial_index_error` for a bad index.
    add = function(i, delta) {
      i <- check_index(i, length(private$values))
      delta <- as_numeric_vector(delta, "delta")
      if (length(delta) != 1L) raise_value_error("delta must be a single number")
      values <- private$values; tree <- private$tree
      # Detach so the writes below are in place (writing an element of an R6
      # field directly would copy the whole vector; see dynamic_array.R).
      private$values <- NULL; private$tree <- NULL
      values[i + 1L] <- values[i + 1L] + delta
      k <- i + 1L
      while (k <= length(tree)) {
        tree[k] <- tree[k] + delta
        k <- k + ds_lowbit(k)
      }
      private$values <- values; private$tree <- tree
      invisible(NULL)
    },

    #' @description a[i] = value, done as add(i, value - a[i]). O(log n).
    #' @param i 0-based index.
    #' @param value A single number.
    #' @return NULL, invisibly; `tutorial_index_error` for a bad index.
    update = function(i, value) {
      i <- check_index(i, length(private$values))
      value <- as_numeric_vector(value, "value")
      if (length(value) != 1L) raise_value_error("value must be a single number")
      self$add(i, value - private$values[i + 1L])
    },

    #' @description The value a[i]. O(1).
    #' @param i 0-based index.
    #' @return A number; `tutorial_index_error` for a bad index.
    get = function(i) private$values[check_index(i, length(private$values)) + 1L],

    #' @description Number of elements. O(1).
    #' @return An integer.
    size = function() length(private$values),

    #' @description The current array. O(n).
    #' @return A numeric vector.
    to_list = function() private$values
  ),

  private = list(
    values = NULL,
    tree = NULL,

    # Sum of the first `count` elements (1-based prefix length; 0 gives 0).
    prefix = function(count) {
      total <- 0
      k <- as.integer(count)
      while (k > 0L) {
        total <- total + private$tree[k]
        k <- k - ds_lowbit(k)
      }
      total
    }
  )
)
