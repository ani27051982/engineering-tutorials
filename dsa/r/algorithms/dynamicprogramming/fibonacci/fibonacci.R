# algorithms/dynamicprogramming/fibonacci/fibonacci.R
#
# Fibonacci numbers, shown both ways dynamic programming can be written:
#   * top-down (memoization): write the natural recursion, cache results
#   * bottom-up (tabulation): fill a table from the smallest sub-problem up
#
# R note on numbers: R integers are 32-bit (max about 2.1e9), so results are
# doubles. Doubles represent every whole number up to 2^53 exactly.
# fib(70) = 190392490709135 < 2^53, so it stays exact.
#
# Author: Animesh Kumar Dubey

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
  n <- as_whole_count(n, "n")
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
  n <- as_whole_count(n, "n")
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
