# algorithms/bitmanipulation/poweroftwo/is_power_of_two.R
#
# Power-of-two test in O(1) with one bit operation.
#
# Author: Animesh Kumar Dubey

#' Is `n` a power of two?
#'
#' A power of two has exactly one set bit, and `n - 1` flips that bit off
#' and every bit below it on, so `n & (n - 1) == 0` exactly for powers of
#' two ... and for 0, which is why `n > 0` is checked as well. The check
#' comes FIRST, so negative inputs (including `-2^31`, which is NA as an R
#' integer) never reach `bitwAnd()`. (In C, Java, JS or Go write the
#' parentheses: `n & (n - 1) == 0` parses as `n & ((n - 1) == 0)` there.)
#' O(1) time and space.
#'
#' @param n Whole number in `[-2^31, 2^31 - 1]`.
#' @return TRUE or FALSE. Never an error for a whole number in range;
#'   `tutorial_value_error` for anything that is not a single whole number
#'   or is outside the 32-bit range.
#' @examples
#' is_power_of_two(1024)  # TRUE
#' is_power_of_two(0)     # FALSE
is_power_of_two <- function(n) {
  if (!is.numeric(n) || length(n) != 1L || is.na(n) || n != floor(n) || n < -2^31 || n >= 2^31) {
    raise_value_error("n must be a single whole number in [-2^31, 2^31)")
  }
  if (n <= 0) return(FALSE)
  x <- as.integer(n)
  bitwAnd(x, x - 1L) == 0L
}

# ---- Demo -------------------------------------------------------------------

#' Demo: the n & (n - 1) test.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript algorithms/bitmanipulation/poweroftwo/is_power_of_two.R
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

    cat("== Power of two ==\n")
    for (n in c(1, 2, 6, 64, 1024)) show(sprintf("is_power_of_two(%d)", n), is_power_of_two(n))
    show("is_power_of_two(0)", is_power_of_two(0))    # edge case: no bits set
    show("is_power_of_two(-8)", is_power_of_two(-8))  # edge case: negatives never are
    show("is_power_of_two(2.5)", is_power_of_two(2.5))  # error path
  })
}
