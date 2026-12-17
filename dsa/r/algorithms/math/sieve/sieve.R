# algorithms/math/sieve/sieve.R
#
# The sieve of Eratosthenes.
#
# Author: Animesh Kumar Dubey

#' All primes up to and including `n`.
#'
#' Start with every number in `2..n` marked prime. For each `p` with
#' `p * p <= n` that is still marked, cross out `p*p, p*p + p, ..., <= n`.
#' Starting at `p * p` is enough: a smaller multiple `k * p` (k < p) has the
#' smaller prime factor of `k` and was crossed out already. The bound is
#' `<= n`, so `n` itself is included when prime (`sieve(97)` ends with 97).
#' R note: crossing out uses a vectorised `seq(p * p, n, by = p)` instead
#' of an inner loop. O(n log log n) time, O(n) space.
#'
#' @param n A whole number; anything below 2 (negatives included) gives
#'   `numeric(0)` without allocating anything.
#' @return Numeric vector of the primes `<= n`, ascending.
#' @examples
#' sieve(30)  # 2 3 5 7 11 13 17 19 23 29
sieve <- function(n) {
  if (!is.numeric(n) || length(n) != 1L || is.na(n) || n != floor(n)) {
    raise_value_error("n must be a single whole number")
  }
  if (n < 2) return(numeric(0))
  is_prime <- rep(TRUE, n)             # is_prime[k] answers "is k prime?" (k = 1..n)
  is_prime[1] <- FALSE
  p <- 2
  while (p * p <= n) {
    if (is_prime[p]) is_prime[seq(p * p, n, by = p)] <- FALSE
    p <- p + 1
  }
  as.numeric(which(is_prime))
}
