# algorithms/bitmanipulation/countsetbits/count_set_bits.R
#
# Population count with Brian Kernighan's trick.
#
# R note: bitwAnd() and friends work on 32-bit signed integers, and
# -2^31 is NA_integer_ in R, so this lesson accepts 0 <= n < 2^31 and checks
# the range BEFORE any bit operation.
#
# Author: Animesh Kumar Dubey

#' Number of 1 bits in `n` (Kernighan's trick).
#'
#' `n & (n - 1)` clears the lowest set bit of `n` (the borrow turns that bit
#' to 0 and the zeros below it to 1s, which the AND removes again), so the
#' loop runs once per set bit, not once per bit position. Shifting right
#' until 0 also works for n >= 0, but with an arithmetic shift a negative
#' number never reaches 0: the range check rules that out.
#' O(number of set bits) time, at most 31; O(1) space.
#'
#' @param n Whole number with `0 <= n < 2^31`.
#' @return The count of set bits, a double.
#'   `tutorial_value_error` when `n` is negative or `>= 2^31`.
#' @examples
#' count_set_bits(255)         # 8
#' count_set_bits(2^31 - 1)    # 31
count_set_bits <- function(n) {
  if (!is.numeric(n) || length(n) != 1L || is.na(n) || n != floor(n)) {
    raise_value_error("n must be a single whole number")
  }
  if (n < 0 || n >= 2^31) raise_value_error("n must be in [0, 2^31)")
  x <- as.integer(n)
  count <- 0
  while (x != 0L) {
    x <- bitwAnd(x, x - 1L)    # drop the lowest set bit
    count <- count + 1
  }
  count
}

# ---- Demo -------------------------------------------------------------------

#' Demo: Kernighan's trick on a few numbers.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript algorithms/bitmanipulation/countsetbits/count_set_bits.R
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

    cat("== Count set bits ==\n")
    for (n in c(0, 1, 7, 12, 255)) show(sprintf("count_set_bits(%d)", n), count_set_bits(n))
    show("count_set_bits(2^31 - 1)", count_set_bits(2^31 - 1))  # edge case: the largest input
    show("count_set_bits(-1)", count_set_bits(-1))              # error path
  })
}
