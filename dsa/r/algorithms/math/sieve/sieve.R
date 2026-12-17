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

# ---- Demo -------------------------------------------------------------------

#' Demo: all primes up to n.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript algorithms/math/sieve/sieve.R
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

    cat("== Sieve of Eratosthenes ==\n")
    show("sieve(30)", sieve(30))
    show("length(sieve(1000))", length(sieve(1000)))
    show("sieve(2)", sieve(2))
    show("sieve(1)", sieve(1))      # edge case: no primes
    show("sieve(10.5)", sieve(10.5))  # error path
  })
}
