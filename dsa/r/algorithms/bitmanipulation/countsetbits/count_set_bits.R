# algorithms/bitmanipulation/countsetbits/count_set_bits.R
#
# Population count with Brian Kernighan's trick.
#
# R note: bitwAnd() and friends work on 32-bit signed integers, and
# -2^31 is NA_integer_ in R, so this lesson accepts 0 <= n < 2^31 and checks
# the range BEFORE any bit operation.
#
# Author: Animesh Kumar Dubey

#' Number of 1 bits in `n` (Kernighan's trick).
#'
#' `n & (n - 1)` clears the lowest set bit of `n` (the borrow turns that bit
#' to 0 and the zeros below it to 1s, which the AND removes again), so the
#' loop runs once per set bit, not once per bit position. Shifting right
#' until 0 also works for n >= 0, but with an arithmetic shift a negative
#' number never reaches 0: the range check rules that out.
#' O(number of set bits) time, at most 31; O(1) space.
#'
#' @param n Whole number with `0 <= n < 2^31`.
#' @return The count of set bits, a double.
#'   `tutorial_value_error` when `n` is negative or `>= 2^31`.
#' @examples
#' count_set_bits(255)         # 8
#' count_set_bits(2^31 - 1)    # 31
count_set_bits <- function(n) {
  if (!is.numeric(n) || length(n) != 1L || is.na(n) || n != floor(n)) {
    raise_value_error("n must be a single whole number")
  }
  if (n < 0 || n >= 2^31) raise_value_error("n must be in [0, 2^31)")
  x <- as.integer(n)
  count <- 0
  while (x != 0L) {
    x <- bitwAnd(x, x - 1L)    # drop the lowest set bit
    count <- count + 1
  }
  count
}
