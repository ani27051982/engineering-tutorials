# algorithms/backtracking/subsets/subsets.R
#
# The power set by backtracking (pre-order). Compare with
# ../../bitmanipulation/bitmasksubsets, which lists the same subsets in mask order.
#
# Author: Animesh Kumar Dubey

#' All 2^n subsets of `items`, in backtracking pre-order.
#'
#' `go(start)`: first record the current subset (every node of the search
#' tree is an answer, not only the leaves), then for each position
#' `i = start..n` add `items[i]`, recurse with `go(i + 1)` and remove it again.
#' Starting at `i + 1` means positions are only ever added in increasing
#' order, so no subset appears twice. `c(1, 2, 3)` gives
#' `(), (1), (1 2), (1 2 3), (1 3), (2), (2 3), (3)`.
#' Elements keep their input order; equal values are not merged.
#' O(n * 2^n) time, O(n) recursion depth.
#'
#' @param items An atomic vector (numbers or strings) or a list of single values.
#' @return List of 2^n vectors, starting with the empty one.
#'   `tutorial_value_error` for NA or non-atomic input.
#' @examples
#' subsets(c(1, 2))  # numeric(0), 1, c(1, 2), 2
subsets <- function(items) {
  if (is.list(items)) items <- unlist(items)
  if (is.null(items)) items <- numeric(0)
  if (!is.atomic(items) || anyNA(items)) raise_value_error("items must be an atomic vector without NA")
  if (is.numeric(items)) items <- as.numeric(items)
  n <- length(items)
  current <- integer(0)          # positions in the current subset
  out <- list()
  go <- function(start) {
    out[[length(out) + 1L]] <<- items[current]     # emit at EVERY node (pre-order)
    for (i in seq_len(n - start + 1L) + start - 1L) {   # i = start..n (empty when start > n)
      current <<- c(current, i)
      go(i + 1L)
      current <<- current[-length(current)]         # undo
    }
  }
  go(1L)
  out
}
