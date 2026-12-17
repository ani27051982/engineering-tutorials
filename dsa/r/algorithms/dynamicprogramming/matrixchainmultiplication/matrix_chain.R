# algorithms/dynamicprogramming/matrixchainmultiplication/matrix_chain.R
#
# Matrix chain multiplication: the cheapest way to parenthesise A1 A2 ... An.
# Interval DP over sub-chains of increasing length.
#
# Author: Animesh Kumar Dubey

#' Cheapest parenthesisation of a chain of matrix products.
#'
#' Matrix `Ai` (1-based, `i = 1..n`, `n = length(dims) - 1`) has shape
#' `dims[i-1] x dims[i]` (0-based `dims`; in R code `dims[i] x dims[i + 1]`).
#' `cost[i, j]` = fewest scalar multiplications for `Ai..Aj`:
#' `cost[i, i] = 0` and
#' `cost[i, j] = min over k in i..j-1 of cost[i, k] + cost[k+1, j] + d(i-1) d(k) d(j)`,
#' where `d(k)` is the dimension shared by `Ak` and `Ak+1`. Sub-chains are
#' filled by increasing length so both halves are always ready.
#'
#' Tie-break (makes the answer unique): `k` is scanned upwards and replaced
#' only on a strictly smaller cost, so the SMALLEST optimal split wins.
#' The parenthesisation wraps every product of two or more matrices in one
#' pair of parentheses: "A1", "(A1A2)", "((A1A2)A3)".
#' O(n^3) time, O(n^2) space.
#'
#' @param dims Numeric vector of at least 2 positive whole dimensions.
#' @return `list(cost = <double>, parenthesization = <string>)`.
#'   `tutorial_value_error` for fewer than 2 dimensions or any dimension <= 0.
#' @examples
#' matrix_chain(c(40, 20, 30, 10, 30))  # cost 26000, "((A1(A2A3))A4)"
matrix_chain <- function(dims) {
  d <- as_numeric_vector(dims, "dims")
  if (length(d) < 2L) raise_value_error("matrix_chain needs at least 2 dimensions (one matrix)")
  if (any(d <= 0) || any(d != floor(d))) raise_value_error("dimensions must be positive whole numbers")
  n <- length(d) - 1L
  # In R, dimension d_k (0-based in the formula above) is d[k + 1].
  cost <- matrix(0, n, n)
  split <- matrix(0L, n, n)
  for (len in seq_len(n - 1L) + 1L) {          # 2..n (empty when n == 1)
    for (i in seq_len(n - len + 1L)) {
      j <- i + len - 1L
      best <- Inf
      for (k in i:(j - 1L)) {
        candidate <- cost[i, k] + cost[k + 1L, j] + d[i] * d[k + 1L] * d[j + 1L]
        if (candidate < best) {               # strict: keeps the smallest k on ties
          best <- candidate
          split[i, j] <- k
        }
      }
      cost[i, j] <- best
    }
  }
  # Build the string from the split table (recursion depth <= n).
  paren <- function(i, j) {
    if (i == j) return(paste0("A", i))
    k <- split[i, j]
    paste0("(", paren(i, k), paren(k + 1L, j), ")")
  }
  list(cost = cost[1L, n], parenthesization = paren(1L, n))
}
