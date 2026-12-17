# algorithms/math/gcdlcm/gcd_lcm.R
#
# Greatest common divisor (Euclid) and least common multiple.
# R note: numbers are doubles, exact for whole numbers up to 2^53, so an lcm
# such as 8,117,355,456 (beyond R's 32-bit integers) is still exact.
#
# Author: Animesh Kumar Dubey

#' Check a single whole number argument (private helper).
#'
#' @param x Candidate value.
#' @param name Argument name for the error message.
#' @return `x` as a double; `tutorial_value_error` otherwise.
#' @keywords internal
more_whole_number <- function(x, name) {
  if (!is.numeric(x) || length(x) != 1L || is.na(x) || x != floor(x) || abs(x) > 2^53) {
    raise_value_error(sprintf("%s must be a single whole number", name))
  }
  as.numeric(x)
}

#' Greatest common divisor by Euclid's algorithm.
#'
#' `gcd(a, b) = gcd(b, a mod b)` until `b` is 0. Working on absolute values
#' keeps the result `>= 0` (`%%` of negatives is a classic source of a
#' negative gcd in other languages). `gcd(a, 0) = |a|`, `gcd(0, 0) = 0`.
#' O(log min(|a|, |b|)) steps (the remainders shrink at least as fast as
#' Fibonacci numbers), O(1) space.
#'
#' @param a,b Whole numbers (negatives allowed).
#' @return The gcd, a non-negative double.
#' @examples
#' gcd(12, 18)   # 6
#' gcd(-4, -6)   # 2
gcd <- function(a, b) {
  a <- abs(more_whole_number(a, "a"))
  b <- abs(more_whole_number(b, "b"))
  while (b != 0) {
    remainder <- a %% b
    a <- b
    b <- remainder
  }
  a
}

#' Least common multiple.
#'
#' `|a| / gcd(a, b) * |b|`: divide FIRST so the intermediate value is never
#' larger than the result (`a * b / gcd` overflows 32-bit integers for
#' `123456, 789012`). 0 when either argument is 0 (which also avoids
#' dividing by `gcd(0, 0) = 0`). O(log min(|a|, |b|)), O(1) space.
#'
#' @param a,b Whole numbers (negatives allowed).
#' @return The lcm, a non-negative double.
#' @examples
#' lcm(4, 6)              # 12
#' lcm(123456, 789012)    # 8117355456
lcm <- function(a, b) {
  a <- more_whole_number(a, "a")
  b <- more_whole_number(b, "b")
  if (a == 0 || b == 0) return(0)
  abs(a) / gcd(a, b) * abs(b)
}

# ---- Demo -------------------------------------------------------------------

#' Demo: Euclid's algorithm and lcm from gcd.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript algorithms/math/gcdlcm/gcd_lcm.R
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

    cat("== GCD and LCM ==\n")
    show("gcd(12, 18)", gcd(12, 18))
    show("lcm(4, 6)", lcm(4, 6))
    show("gcd(-4, -6)", gcd(-4, -6))
    # lcm divides before it multiplies, so it stays exact beyond 32 bits.
    show("lcm(123456, 789012)", lcm(123456, 789012))
    show("gcd(0, 0)", gcd(0, 0))     # edge case
    show("gcd(1.5, 3)", gcd(1.5, 3))  # error path
  })
}
