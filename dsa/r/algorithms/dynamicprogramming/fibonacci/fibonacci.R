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

# ---- Demo -------------------------------------------------------------------

#' Demo: the iterative, memoised and bottom-up versions agree.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript algorithms/dynamicprogramming/fibonacci/fibonacci.R
#'
#' The block runs only when Rscript executes this file as a script, where
#' `sys.nframe()` is 0. load_all.R, run_tests.R and
#' dsa_r_check_unique_names() source the file from inside a function
#' (`sys.nframe() > 0`), so for them it does nothing; the demo's helpers live
#' inside local() so it adds no top-level names either.
if (sys.nframe() == 0L) {
  # Load every lesson the way the tests do. source() runs at top level so
  # that load_all.R can find its own folder from the path it was given.
  source(local({
    script <- grep("^--file=", commandArgs(trailingOnly = FALSE), value = TRUE)[[1L]]
    dir <- dirname(normalizePath(sub("^--file=", "", script)))
    while (!file.exists(file.path(dir, "load_all.R"))) {
      if (identical(dirname(dir), dir)) stop("cannot find load_all.R above ", script)
      dir <- dirname(dir)
    }
    file.path(dir, "load_all.R")
  }))
  local({
    # fmt(): one value as text; vectors and lists in [..], strings quoted.
    fmt <- function(x) {
      if (is.null(x)) return("NULL")
      if (is.environment(x)) return(paste0("<", class(x)[[1L]], ">"))
      if (is.list(x)) return(paste0("[", paste(vapply(x, fmt, ""), collapse = ", "), "]"))
      text <- if (is.character(x)) sprintf("\"%s\"", x) else
        vapply(x, function(v) format(v, scientific = FALSE, digits = 10), "")
      if (length(x) == 1L) text else paste0("[", paste(text, collapse = ", "), "]")
    }
    # show(): print "label -> value"; a tutorial error is caught and printed,
    # so the demo can show an error path and keep going.
    show <- function(label, expr) {
      value <- tryCatch(fmt(expr), tutorial_error = function(e) paste("error:", conditionMessage(e)))
      cat(label, " -> ", value, "\n", sep = "")
    }
    say <- function(...) cat(sprintf(...), "\n", sep = "")

    cat("== Fibonacci ==\n")
    show("fibonacci(0..10)", vapply(0:10, fibonacci, numeric(1)))
    show("fibonacci_memo(30)", fibonacci_memo(30))
    show("fibonacci_bottom_up(30)", fibonacci_bottom_up(30))
    # Doubles are exact up to 2^53, and fib(70) is still below that.
    show("fibonacci(70)", fibonacci(70))
    show("fibonacci(0)", fibonacci(0))    # edge case
    show("fibonacci(-1)", fibonacci(-1))  # error path
  })
}
