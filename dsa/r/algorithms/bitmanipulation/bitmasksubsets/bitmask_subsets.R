# algorithms/bitmanipulation/bitmasksubsets/bitmask_subsets.R
#
# The power set by counting: the numbers 0 .. 2^n - 1 written in binary are
# exactly the n-bit membership masks. Compare with ../../backtracking/subsets,
# which lists the same subsets in a different order.
#
# Author: Animesh Kumar Dubey

#' All subsets of `items`, in bit-mask order.
#'
#' For `mask = 0, 1, ..., 2^n - 1` (the last mask, all bits set, is the full
#' set: stopping before it is a classic off-by-one), the subset holds
#' `items[i]` for every set bit `i` (bit 0 = first item), listed in index
#' order. `c(1, 2, 3)` gives `(), (1), (2), (1 2), (3), (1 3), (2 3), (1 2 3)`.
#' Equal values are not merged.
#' O(n * 2^n) time and output size. At most 20 items (2^20 ~ 1 million
#' subsets), checked before anything is generated.
#'
#' @param items An atomic vector (numbers or strings) or a list of single values.
#' @return List of 2^n vectors, starting with the empty one.
#'   `tutorial_value_error` for more than 20 items.
#' @examples
#' bitmask_subsets(c(1, 2))  # numeric(0), 1, 2, c(1, 2)
bitmask_subsets <- function(items) {
  if (is.list(items)) items <- unlist(items)
  if (is.null(items)) items <- numeric(0)
  if (!is.atomic(items) || anyNA(items)) raise_value_error("items must be an atomic vector without NA")
  if (is.numeric(items)) items <- as.numeric(items)
  n <- length(items)
  if (n > 20L) raise_value_error("bitmask_subsets takes at most 20 items")
  bit <- as.integer(2^(seq_len(n) - 1L))   # bit[i] = 1 << (i - 1)
  lapply(seq_len(2^n) - 1L, function(mask) items[bitwAnd(mask, bit) != 0L])
}
