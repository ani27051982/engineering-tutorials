# algorithms/bitmanipulation/singlenumber/single_number.R
#
# The value that appears once among pairs, by XOR.
#
# R note: bitwXor() works on 32-bit signed integers, and the bit pattern
# 0x80000000 (-2^31) is NA_integer_ in R. XOR-ing two valid inputs can
# produce exactly that pattern (for example -1 and 2^31 - 1), which would
# turn the whole result into NA. So the 32 bits are handled as two 16-bit
# halves, each of which bitwXor() takes without trouble, and the signed
# value is rebuilt at the end.
#
# Author: Animesh Kumar Dubey

#' The element that appears once when every other appears exactly twice.
#'
#' XOR is associative and commutative, `x ^ x = 0` and `x ^ 0 = x`, so
#' XOR-ing everything cancels the pairs and leaves the lonely value. The
#' accumulator starts at 0, the XOR identity (starting at the first element
#' and then XOR-ing it again cancels it).
#' Precondition (not checked): every value but one appears exactly twice;
#' on other inputs the result is unspecified.
#' O(n) time, O(1) extra space.
#'
#' @param nums Whole numbers in `[-(2^31 - 1), 2^31 - 1]`; negatives allowed.
#' @return The single value. `tutorial_value_error` for an empty input (or
#'   values that are not 32-bit whole numbers).
#' @examples
#' single_number(c(4, 1, 2, 1, 2))  # 4
single_number <- function(nums) {
  xs <- as_numeric_vector(nums, "nums")
  if (length(xs) == 0L) raise_value_error("single_number needs at least one value")
  if (any(xs != floor(xs)) || any(abs(xs) >= 2^31)) {
    raise_value_error("values must be whole numbers in [-(2^31 - 1), 2^31 - 1]")
  }
  unsigned <- xs %% 2^32                 # two's-complement bit pattern as 0..2^32-1
  high <- as.integer(unsigned %/% 65536) # upper 16 bits
  low <- as.integer(unsigned %% 65536)   # lower 16 bits
  acc_high <- 0L
  acc_low <- 0L
  for (i in seq_along(xs)) {
    acc_high <- bitwXor(acc_high, high[i])
    acc_low <- bitwXor(acc_low, low[i])
  }
  result <- acc_high * 65536 + acc_low
  if (result >= 2^31) result - 2^32 else result   # back to a signed value
}

# ---- Demo -------------------------------------------------------------------

#' Demo: XOR cancels every pair and leaves the one unpaired value.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript algorithms/bitmanipulation/singlenumber/single_number.R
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

    cat("== Single number ==\n")
    show("single_number(c(4, 1, 2, 1, 2))", single_number(c(4, 1, 2, 1, 2)))
    show("single_number(c(7))", single_number(c(7)))
    show("single_number(c(-1, -1, -2147483647))", single_number(c(-1, -1, -2147483647)))  # edge case
    show("single_number(numeric(0))", single_number(numeric(0)))  # error path
  })
}
