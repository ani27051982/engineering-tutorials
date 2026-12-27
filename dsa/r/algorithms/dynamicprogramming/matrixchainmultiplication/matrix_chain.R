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
#' Large dimensions: a split that costs more than 2^53 is rounded, but it stays
#' large, so it still loses to an exact cheaper one (in 64-bit integers it could
#' wrap to a small number and win). Only the final minimum has to be exact.
#'
#' @param dims Numeric vector of at least 2 positive whole dimensions.
#' @return `list(cost = <double>, parenthesization = <string>)`.
#'   `tutorial_value_error` for fewer than 2 dimensions, any dimension <= 0, or
#'   a minimum cost above 2^53 - 1.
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
  list(cost = require_exact(cost[1L, n], "the minimum cost"), parenthesization = paren(1L, n))
}

# ---- Demo -------------------------------------------------------------------

#' Demo: the cheapest parenthesization of a matrix product.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript algorithms/dynamicprogramming/matrixchainmultiplication/matrix_chain.R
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

    cat("== Matrix chain multiplication ==\n")
    r <- matrix_chain(c(40, 20, 30, 10, 30))
    say("matrix_chain(40, 20, 30, 10, 30) -> cost %s, %s", fmt(r$cost), r$parenthesization)
    r <- matrix_chain(c(10, 10, 10, 10))
    say("matrix_chain(10, 10, 10, 10) -> cost %s, %s (ties take the smallest split)", fmt(r$cost), r$parenthesization)
    r <- matrix_chain(c(10, 20))
    say("matrix_chain(10, 20) -> cost %s, %s", fmt(r$cost), r$parenthesization)  # edge case: one matrix
    show("matrix_chain(c(10))", matrix_chain(c(10)))  # error path: no matrix
  })
}
