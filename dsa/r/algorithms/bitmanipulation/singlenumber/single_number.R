# algorithms/bitmanipulation/singlenumber/single_number.R
#
# The value that appears once among pairs, by XOR.
#
# R note: bitwXor() works on 32-bit signed integers, and the bit pattern
# 0x80000000 (-2^31) is NA_integer_ in R. XOR-ing two valid inputs can
# produce exactly that pattern (for example -1 and 2^31 - 1), which would
# turn the whole result into NA. So the 32 bits are handled as two 16-bit
# halves, each of which bitwXor() takes without trouble, and the signed
# value is rebuilt at the end.
#
# Author: Animesh Kumar Dubey

#' The element that appears once when every other appears exactly twice.
#'
#' XOR is associative and commutative, `x ^ x = 0` and `x ^ 0 = x`, so
#' XOR-ing everything cancels the pairs and leaves the lonely value. The
#' accumulator starts at 0, the XOR identity (starting at the first element
#' and then XOR-ing it again cancels it).
#' Precondition (not checked): every value but one appears exactly twice;
#' on other inputs the result is unspecified.
#' O(n) time, O(1) extra space.
#'
#' @param nums Whole numbers in `[-(2^31 - 1), 2^31 - 1]`; negatives allowed.
#' @return The single value. `tutorial_value_error` for an empty input (or
#'   values that are not 32-bit whole numbers).
#' @examples
#' single_number(c(4, 1, 2, 1, 2))  # 4
single_number <- function(nums) {
  xs <- as_numeric_vector(nums, "nums")
  if (length(xs) == 0L) raise_value_error("single_number needs at least one value")
  if (any(xs != floor(xs)) || any(abs(xs) >= 2^31)) {
    raise_value_error("values must be whole numbers in [-(2^31 - 1), 2^31 - 1]")
  }
  unsigned <- xs %% 2^32                 # two's-complement bit pattern as 0..2^32-1
  high <- as.integer(unsigned %/% 65536) # upper 16 bits
  low <- as.integer(unsigned %% 65536)   # lower 16 bits
  acc_high <- 0L
  acc_low <- 0L
  for (i in seq_along(xs)) {
    acc_high <- bitwXor(acc_high, high[i])
    acc_low <- bitwXor(acc_low, low[i])
  }
  result <- acc_high * 65536 + acc_low
  if (result >= 2^31) result - 2^32 else result   # back to a signed value
}
