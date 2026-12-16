# algorithms/dynamicprogramming/dynamic_programming.R
#
# Dynamic programming = recursion + remembering answers to sub-problems.
# Two styles are shown:
#   * top-down (memoization): write the natural recursion, cache results
#   * bottom-up (tabulation): fill a table from the smallest sub-problem up
#
# R note on numbers: R integers are 32-bit (max about 2.1e9), so every
# result here is a double. Doubles represent every whole number up to 2^53
# exactly, and fib(70) = 190392490709135 < 2^53, so the answers stay exact.

#' Check a single non-negative whole number argument.
#'
#' @param x Candidate value.
#' @param name Argument name for the error message.
#' @return `x` as a double.
#' @keywords internal
check_count <- function(x, name) {
  if (!is.numeric(x) || length(x) != 1L || is.na(x) || x < 0 || x != floor(x)) {
    raise_value_error(sprintf("%s must be a single non-negative whole number", name))
  }
  as.numeric(x)
}

#' Fibonacci number, top-down with memoization.
#'
#' Plain recursion fib(n - 1) + fib(n - 2) recomputes the same values
#' exponentially often (about 1.6^n calls). Caching each answer in an
#' environment the first time it is computed makes it O(n) time and space.
#' Recursion depth is n, so keep n well below R's ~5,000 nesting limit;
#' use `fibonacci_bottom_up` for large n.
#'
#' @param n Non-negative whole number (<= 78 stays exact in a double).
#' @return fib(n) as a double; fib(0) = 0, fib(1) = 1.
#' @examples
#' fibonacci_memo(10)  # 55
fibonacci_memo <- function(n) {
  n <- check_count(n, "n")
  memo <- new.env(parent = emptyenv())  # key: as.character(k), value: fib(k)
  fib <- function(k) {
    if (k < 2) return(k)
    key <- as.character(k)
    if (!is.null(memo[[key]])) return(memo[[key]])
    value <- fib(k - 1) + fib(k - 2)
    memo[[key]] <- value
    value
  }
  fib(n)
}

#' Fibonacci number, bottom-up with two rolling variables.
#'
#' Only the last two values are ever needed, so the "table" shrinks to two
#' variables: O(n) time, O(1) space, no recursion.
#'
#' @param n Non-negative whole number.
#' @return fib(n) as a double.
#' @examples
#' fibonacci_bottom_up(70)  # 190392490709135
fibonacci_bottom_up <- function(n) {
  n <- check_count(n, "n")
  a <- 0  # fib(i)
  b <- 1  # fib(i + 1)
  for (i in seq_len(n)) {
    next_b <- a + b
    a <- b
    b <- next_b
  }
  a
}

#' Fibonacci number (the default entry point; bottom-up).
#'
#' @param n Non-negative whole number.
#' @return fib(n) as a double.
#' @examples
#' fibonacci(50)  # 12586269025
fibonacci <- function(n) fibonacci_bottom_up(n)

#' Fewest coins that add up to `amount` (unlimited coins of each value).
#'
#' dp[x] = fewest coins for amount x = 1 + min over coins c <= x of dp[x - c].
#' Greedy (always the largest coin) fails for coins like 1, 3, 4 and amount
#' 6 (greedy 4+1+1, optimum 3+3), which is why DP is needed.
#' O(amount * length(coins)) time, O(amount) space.
#'
#' @param coins Vector of positive whole coin values.
#' @param amount Non-negative whole target.
#' @return Minimum number of coins, or -1 if the amount cannot be made.
#' @examples
#' coin_change(c(1, 2, 5), 11)  # 3
coin_change <- function(coins, amount) {
  coins <- unlist(coins)
  amount <- check_count(amount, "amount")
  if (length(coins) > 0 && (!is.numeric(coins) || any(coins <= 0) || any(coins != floor(coins)))) {
    raise_value_error("coins must be positive whole numbers")
  }
  unreachable <- amount + 1  # more coins than any real answer can need
  dp <- c(0, rep(unreachable, amount))  # dp[x + 1] answers amount x
  for (x in seq_len(amount)) {
    for (c in coins) {
      if (c <= x) dp[x + 1] <- min(dp[x + 1], dp[x - c + 1] + 1)
    }
  }
  if (dp[amount + 1] > amount) -1 else dp[amount + 1]
}

#' Length of the longest common subsequence of two strings.
#'
#' dp[i, j] = LCS of the first i chars of `a` and the first j chars of `b`:
#' equal last chars extend the diagonal, otherwise take the better of
#' dropping one char from either string. O(|a| * |b|) time and space.
#'
#' @param a,b Character strings.
#' @return The LCS length.
#' @examples
#' lcs("abcde", "ace")  # 3
lcs <- function(a, b) {
  if (!is.character(a) || !is.character(b) || length(a) != 1L || length(b) != 1L) {
    raise_value_error("lcs needs two single strings")
  }
  xs <- strsplit(a, "")[[1]]
  ys <- strsplit(b, "")[[1]]
  # Row/column 1 is the empty prefix, so dp[i + 1, j + 1] answers (i, j).
  dp <- matrix(0, nrow = length(xs) + 1, ncol = length(ys) + 1)
  for (i in seq_along(xs)) {
    for (j in seq_along(ys)) {
      dp[i + 1, j + 1] <- if (xs[i] == ys[j]) dp[i, j] + 1 else max(dp[i, j + 1], dp[i + 1, j])
    }
  }
  dp[length(xs) + 1, length(ys) + 1]
}

#' 0/1 knapsack: best total value within a weight capacity.
#'
#' dp[c] = best value with capacity c using the items seen so far. Capacity
#' is walked DOWNWARDS for each item so dp[c - w] still means "without this
#' item"; walking upwards would let one item be taken twice (that is the
#' unbounded knapsack). O(n * capacity) time, O(capacity) space.
#'
#' @param weights Positive whole item weights.
#' @param values Item values (same length as `weights`).
#' @param capacity Non-negative whole capacity.
#' @return Maximum total value.
#' @examples
#' knapsack(c(1, 3, 4, 5), c(1, 4, 5, 7), 7)  # 9
knapsack <- function(weights, values, capacity) {
  weights <- unlist(weights)
  values <- unlist(values)
  capacity <- check_count(capacity, "capacity")
  if (length(weights) != length(values)) raise_value_error("weights and values must have the same length")
  dp <- numeric(capacity + 1)  # dp[c + 1] answers capacity c
  for (k in seq_along(weights)) {
    w <- weights[k]
    if (w > capacity) next
    for (c in seq(capacity, w, by = -1)) {
      dp[c + 1] <- max(dp[c + 1], dp[c - w + 1] + values[k])
    }
  }
  dp[capacity + 1]
}
