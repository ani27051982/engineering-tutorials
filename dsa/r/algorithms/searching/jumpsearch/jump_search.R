# algorithms/searching/jumpsearch/jump_search.R
#
# Jump search: jump through a sorted vector in blocks of floor(sqrt(n)),
# then scan the one block that can hold the target.
#
# Positions in results are 0-based and -1 means "not found", exactly like
# the other five languages (see dsa/r/README.md).
#
# Author: Animesh Kumar Dubey

#' Jump search returning the LEFTMOST match.
#'
#' `step = floor(sqrt(n))`, computed exactly with `integer_sqrt()` from
#' binarysearchonanswer (no floating-point square root). Blocks are
#' `[prev, end)`; we jump while the LAST element of the current block,
#' `items[end - 1]`, is still below the target. Every block we jump over ends
#' below the target, so the first block whose last element is >= target is the
#' only place the leftmost copy can be. Then scan that block left to right,
#' stopping early at the first element greater than the target.
#' O(sqrt(n)) comparisons (at most sqrt(n) jumps plus one block), O(1) space.
#' Useful when jumping forward is cheap but stepping back is expensive.
#'
#' @param xs Numeric vector sorted ascending (duplicates allowed).
#' @param target Value to find.
#' @return 0-based index of the first occurrence, or -1.
#' @examples
#' jump_search(c(0, 1, 1, 2, 3, 5, 8, 13, 21), 1)  # 1
jump_search <- function(xs, target) {
  a <- as_numeric_vector(xs, "search input")
  if (!is.numeric(target) || length(target) != 1L || is.na(target)) raise_value_error("target must be a single number")
  n <- length(a)
  if (n == 0L) return(-1L)
  step <- integer_sqrt(n)  # >= 1 because n >= 1
  prev <- 0
  end <- step
  while (end < n && a[end] < target) {  # a[end] (1-based) is items[end - 1] (0-based)
    prev <- end
    end <- end + step
  }
  for (i in prev:(min(end, n) - 1)) {  # 0-based scan of the block [prev, min(end, n))
    if (a[i + 1] == target) return(i)
    if (a[i + 1] > target) return(-1L)
  }
  -1L
}
