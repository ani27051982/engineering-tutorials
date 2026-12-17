# datastructures/rangequery/segment_tree.R
#
# Segment tree over an integer array: range SUM and range MIN over any
# inclusive range [l, r] in O(log n), with point assignment in O(log n).
#
# Layout: a complete binary tree stored in arrays (like a heap), 1-based as
# in most textbooks: node 1 is the root and covers [0, n-1]; node k covering
# [lo, hi] has children 2k (covering [lo, mid]) and 2k + 1 ([mid + 1, hi]),
# mid = (lo + hi) %/% 2. Leaves are single elements. With this recursive
# halving any n works (not only powers of two); 4n slots are always enough.
#
# Invariants: sums[k] is the sum and mins[k] the minimum of the node's
# range; `values` holds the plain array so get() and to_list() are O(1)/O(n).
#
# Why it is fast: any range [l, r] splits into at most 2 nodes per level,
# so a query touches O(log n) nodes; an update changes the leaf and the
# O(log n) nodes above it. The recursion depth is only log2(n).
#
# Author: Animesh Kumar Dubey

#' Segment tree with range sum, range min and point assignment.
#'
#' Complexity: construction O(n); `range_sum`, `range_min`, `update` O(log n);
#' `get`, `size` O(1); `to_list` O(n); space O(4n).
#'
#' @examples
#' st <- SegmentTree$new(c(5, 2, 8, 1, 9))
#' st$range_sum(1, 3)   # 11
#' st$range_min(0, 2)   # 2
#' st$update(3, 10)     # assignment: a[3] is now 10
#' st$range_min(1, 4)   # 2
SegmentTree <- R6::R6Class("SegmentTree",
  public = list(
    #' @description Build the tree bottom-up from `values`. O(n).
    #' @param values A numeric vector or list of numbers (may be empty).
    initialize = function(values = numeric(0)) {
      private$values <- as_numeric_vector(values, "segment tree values")
      n <- length(private$values)
      values <- private$values
      sums <- numeric(max(4L * n, 1L))
      mins <- numeric(max(4L * n, 1L))
      # Fill node k covering [lo, hi] and everything below it, children
      # first. `<<-` writes into the local vectors above, in place.
      build <- function(k, lo, hi) {
        if (lo == hi) {
          sums[k] <<- values[lo + 1L]
          mins[k] <<- values[lo + 1L]
          return(invisible(NULL))
        }
        mid <- (lo + hi) %/% 2L
        build(2L * k, lo, mid)
        build(2L * k + 1L, mid + 1L, hi)
        sums[k] <<- sums[2L * k] + sums[2L * k + 1L]
        mins[k] <<- min(mins[2L * k], mins[2L * k + 1L])
      }
      if (n > 0L) build(1L, 0L, n - 1L)
      private$sums <- sums
      private$mins <- mins
    },

    #' @description Sum of a[l..r], both ends included. O(log n).
    #' @param l,r 0-based bounds with `0 <= l <= r < n`.
    #' @return A number; `tutorial_index_error` for a bad range (any range on an empty tree).
    range_sum = function(l, r) {
      private$check_range(l, r)
      private$query(1L, 0L, length(private$values) - 1L, l, r, "sum")
    },

    #' @description Minimum of a[l..r], both ends included. O(log n).
    #' @param l,r 0-based bounds with `0 <= l <= r < n`.
    #' @return A number; `tutorial_index_error` for a bad range.
    range_min = function(l, r) {
      private$check_range(l, r)
      private$query(1L, 0L, length(private$values) - 1L, l, r, "min")
    },

    #' @description ASSIGN a[i] = value (not "add value"), then fix the nodes above the leaf. O(log n).
    #' @param i 0-based index.
    #' @param value A single number.
    #' @return NULL, invisibly; `tutorial_index_error` for a bad index.
    update = function(i, value) {
      i <- check_index(i, length(private$values))
      value <- as_numeric_vector(value, "value")
      if (length(value) != 1L) raise_value_error("value must be a single number")
      values <- private$values; sums <- private$sums; mins <- private$mins
      # Detach so the writes below are in place (writing an element of an R6
      # field directly would copy the whole vector; see dynamic_array.R).
      private$values <- NULL; private$sums <- NULL; private$mins <- NULL
      values[i + 1L] <- value
      # Walk down to the leaf, remembering the path, then recompute upwards.
      node <- 1L; lo <- 0L; hi <- length(values) - 1L
      path <- integer(0)
      while (lo < hi) {
        path <- c(path, node)
        mid <- (lo + hi) %/% 2L
        if (i <= mid) { node <- 2L * node; hi <- mid } else { node <- 2L * node + 1L; lo <- mid + 1L }
      }
      sums[node] <- value
      mins[node] <- value
      for (k in rev(path)) {
        sums[k] <- sums[2L * k] + sums[2L * k + 1L]
        mins[k] <- min(mins[2L * k], mins[2L * k + 1L])
      }
      private$values <- values; private$sums <- sums; private$mins <- mins
      invisible(NULL)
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
    sums = NULL,
    mins = NULL,

    # Combine the parts of [l, r] inside node k's range [lo, hi].
    query = function(k, lo, hi, l, r, kind) {
      if (r < lo || hi < l) return(if (kind == "sum") 0 else Inf)   # disjoint: the neutral element
      if (l <= lo && hi <= r) return(if (kind == "sum") private$sums[k] else private$mins[k])  # fully inside
      mid <- (lo + hi) %/% 2L
      left <- private$query(2L * k, lo, mid, l, r, kind)
      right <- private$query(2L * k + 1L, mid + 1L, hi, l, r, kind)
      if (kind == "sum") left + right else min(left, right)
    },

    check_range = function(l, r) ds_range_check(l, r, length(private$values))
  )
)

# ---- Demo -------------------------------------------------------------------

#' Demo: range sums and minimums with point updates in a segment tree and a Fenwick tree.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript datastructures/rangequery/segment_tree.R
#'
#' The block runs only when Rscript executes this file as a script, where
#' `sys.nframe()` is 0. load_all.R, run_tests.R and
#' dsa_r_check_unique_names() source the file from inside a function
#' (`sys.nframe() > 0`), so for them it does nothing; the demo's helpers live
#' inside local() so it adds no top-level names either.
if (sys.nframe() == 0L) {
  # Load every lesson the way the tests do. source() runs at top level so
  # that load_all.R can find its own folder from the path it was given.
  source(local({
    script <- grep("^--file=", commandArgs(trailingOnly = FALSE), value = TRUE)[[1L]]
    dir <- dirname(normalizePath(sub("^--file=", "", script)))
    while (!file.exists(file.path(dir, "load_all.R"))) {
      if (identical(dirname(dir), dir)) stop("cannot find load_all.R above ", script)
      dir <- dirname(dir)
    }
    file.path(dir, "load_all.R")
  }))
  local({
    # fmt(): one value as text; vectors and lists in [..], strings quoted.
    fmt <- function(x) {
      if (is.null(x)) return("NULL")
      if (is.environment(x)) return(paste0("<", class(x)[[1L]], ">"))
      if (is.list(x)) return(paste0("[", paste(vapply(x, fmt, ""), collapse = ", "), "]"))
      text <- if (is.character(x)) sprintf("\"%s\"", x) else
        vapply(x, function(v) format(v, scientific = FALSE, digits = 10), "")
      if (length(x) == 1L) text else paste0("[", paste(text, collapse = ", "), "]")
    }
    # show(): print "label -> value"; a tutorial error is caught and printed,
    # so the demo can show an error path and keep going.
    show <- function(label, expr) {
      value <- tryCatch(fmt(expr), tutorial_error = function(e) paste("error:", conditionMessage(e)))
      cat(label, " -> ", value, "\n", sep = "")
    }
    say <- function(...) cat(sprintf(...), "\n", sep = "")

    cat("== Range queries (segment tree and Fenwick tree) ==\n")
    st <- SegmentTree$new(c(5, 2, 8, 1))
    say("segment tree on %s", fmt(st$to_list()))
    show("range_sum(1, 3)", st$range_sum(1, 3))
    show("range_min(0, 2)", st$range_min(0, 2))
    st$update(3, 10)  # point assignment, O(log n): only one root-to-leaf path changes
    say("update(3, 10) -> %s", fmt(st$to_list()))
    show("range_min(1, 3)", st$range_min(1, 3))

    ft <- FenwickTree$new(c(3, 2, -1, 6))
    say("Fenwick tree on %s", fmt(ft$to_list()))
    show("prefix_sum(2)", ft$prefix_sum(2))
    ft$add(1, 10)  # Fenwick's natural update is "add delta"
    say("add(1, 10) -> %s", fmt(ft$to_list()))
    show("range_sum(1, 3)", ft$range_sum(1, 3))
    ft$update(0, 0)  # assignment is add(new - old)
    show("update(0, 0) then prefix_sum(3)", ft$prefix_sum(3))
    show("single element range_sum(2, 2)", st$range_sum(2, 2))  # edge case
    show("range_sum(2, 1)", st$range_sum(2, 1))                 # error path: l > r
  })
}
