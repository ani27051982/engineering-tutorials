# algorithms/math/fastpower/fast_power.R
#
# Modular exponentiation by repeated squaring.
#
# R note: R has no 64-bit integers, so products are doubles. A product of
# two residues is at most (mod - 1)^2, which stays below 2^53 (exact) as long
# as mod <= 94,906,265; larger moduli are rejected instead of silently
# returning a rounded answer.
#
# Author: Animesh Kumar Dubey

#' `base^exp mod mod` by square-and-multiply.
#'
#' Read `exp` in binary from the lowest bit: keep `b = base^(2^i) mod mod`
#' (square it every step) and multiply it into the result whenever bit `i`
#' of `exp` is 1. Every product is reduced at once, so numbers never grow
#' beyond `(mod - 1)^2`. A negative base is first normalised into
#' `[0, mod)` (R's `%%` already does that; in C-like languages `%` can be
#' negative). `exp = 0` gives `1 %% mod`, so `0^0 = 1` and anything mod 1 is 0.
#' O(log exp) multiplications, O(1) space.
#'
#' @param base Whole number, `|base| < 2^31`.
#' @param exp Whole number, `0 <= exp < 2^31`.
#' @param mod Whole number, `1 <= mod <= 94906265`.
#' @return The result in `[0, mod)`. `tutorial_value_error` when `exp < 0`,
#'   `mod < 1` or `mod > 94906265`.
#' @examples
#' fast_power(2, 10, 1000)  # 24
#' fast_power(-2, 3, 5)     # 2   (-8 mod 5)
fast_power <- function(base, exp, mod) {
  for (arg in list(list(base, "base"), list(exp, "exp"), list(mod, "mod"))) {
    x <- arg[[1]]
    if (!is.numeric(x) || length(x) != 1L || is.na(x) || x != floor(x)) {
      raise_value_error(sprintf("%s must be a single whole number", arg[[2]]))
    }
  }
  # Doubles, not R integers: an integer product overflows to NA beyond 2^31.
  base <- as.numeric(base); exp <- as.numeric(exp); mod <- as.numeric(mod)
  if (exp < 0) raise_value_error("exp must be >= 0")
  if (mod < 1 || mod > 94906265) raise_value_error("mod must be in 1..94906265 (so products stay exact)")
  if (abs(base) >= 2^31 || exp >= 2^31) raise_value_error("base and exp must be below 2^31 in absolute value")
  result <- 1 %% mod
  b <- ((base %% mod) + mod) %% mod      # into [0, mod)
  e <- exp
  while (e > 0) {
    if (e %% 2 == 1) result <- (result * b) %% mod
    b <- (b * b) %% mod
    e <- e %/% 2
  }
  result
}

# ---- Demo -------------------------------------------------------------------

#' Demo: square-and-multiply exponentiation modulo m.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript algorithms/math/fastpower/fast_power.R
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

    cat("== Fast modular power ==\n")
    show("fast_power(2, 10, 1000)", fast_power(2, 10, 1000))
    show("fast_power(-2, 3, 5)", fast_power(-2, 3, 5))  # the result is always in [0, mod)
    show("fast_power(123456789, 987654321, 1000003)", fast_power(123456789, 987654321, 1000003))
    show("fast_power(0, 0, 7)", fast_power(0, 0, 7))    # edge case: 0^0 = 1
    show("fast_power(2, -1, 7)", fast_power(2, -1, 7))  # error path
  })
}
