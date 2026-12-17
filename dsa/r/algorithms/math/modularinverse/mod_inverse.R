# algorithms/math/modularinverse/mod_inverse.R
#
# Modular inverse with the extended Euclidean algorithm.
#
# Author: Animesh Kumar Dubey

#' The inverse of `a` modulo `m`: the `x` in `[1, m)` with `a * x = 1 (mod m)`.
#'
#' Extended Euclid on `(a mod m, m)` keeps, next to each remainder `r`, a
#' coefficient `s` with `s * a = r (mod m)`. When the remainder reaches
#' `gcd(a, m)`, its coefficient is the inverse if that gcd is 1; otherwise
#' no inverse exists (for example `2 mod 4`) and that is an error, not 0 or 1.
#' The coefficient can be negative, so it is normalised into `[0, m)`
#' (`-3 mod 11` has inverse 7, not -4). A negative `a` is reduced into
#' `[0, m)` first. (When `m` is prime, `fast_power(a, m - 2, m)` gives the
#' same answer by Fermat's little theorem.)
#' O(log m) time, O(1) space.
#'
#' @param a Whole number (negatives allowed).
#' @param m Whole number modulus, `m >= 2`.
#' @return The inverse, a double in `[1, m)`. `tutorial_value_error` when
#'   `m < 2` or `gcd(a, m) != 1` (including `a = 0 mod m`).
#' @examples
#' mod_inverse(3, 11)   # 4, because 3 * 4 = 12 = 1 (mod 11)
mod_inverse <- function(a, m) {
  for (arg in list(list(a, "a"), list(m, "m"))) {
    x <- arg[[1]]
    if (!is.numeric(x) || length(x) != 1L || is.na(x) || x != floor(x) || abs(x) > 2^53) {
      raise_value_error(sprintf("%s must be a single whole number", arg[[2]]))
    }
  }
  a <- as.numeric(a)                     # doubles: R integer products overflow to NA
  m <- as.numeric(m)
  if (m < 2) raise_value_error("m must be >= 2")
  # Invariant: old_s * a = old_r (mod m) and s * a = r (mod m).
  old_r <- a %% m
  r <- m
  old_s <- 1
  s <- 0
  while (r != 0) {
    q <- old_r %/% r
    next_r <- old_r - q * r
    old_r <- r
    r <- next_r
    next_s <- old_s - q * s
    old_s <- s
    s <- next_s
  }
  if (old_r != 1) raise_value_error(sprintf("%s has no inverse modulo %s (gcd is %s)", format(a), format(m), format(old_r)))
  old_s %% m
}
