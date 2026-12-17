# algorithms/bitmanipulation/poweroftwo/is_power_of_two.R
#
# Power-of-two test in O(1) with one bit operation.
#
# Author: Animesh Kumar Dubey

#' Is `n` a power of two?
#'
#' A power of two has exactly one set bit, and `n - 1` flips that bit off
#' and every bit below it on, so `n & (n - 1) == 0` exactly for powers of
#' two ... and for 0, which is why `n > 0` is checked as well. The check
#' comes FIRST, so negative inputs (including `-2^31`, which is NA as an R
#' integer) never reach `bitwAnd()`. (In C, Java, JS or Go write the
#' parentheses: `n & (n - 1) == 0` parses as `n & ((n - 1) == 0)` there.)
#' O(1) time and space.
#'
#' @param n Whole number in `[-2^31, 2^31 - 1]`.
#' @return TRUE or FALSE. Never an error for a whole number in range;
#'   `tutorial_value_error` for anything that is not a single whole number
#'   or is outside the 32-bit range.
#' @examples
#' is_power_of_two(1024)  # TRUE
#' is_power_of_two(0)     # FALSE
is_power_of_two <- function(n) {
  if (!is.numeric(n) || length(n) != 1L || is.na(n) || n != floor(n) || n < -2^31 || n >= 2^31) {
    raise_value_error("n must be a single whole number in [-2^31, 2^31)")
  }
  if (n <= 0) return(FALSE)
  x <- as.integer(n)
  bitwAnd(x, x - 1L) == 0L
}
