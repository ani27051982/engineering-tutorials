# algorithms/searching/binarysearchonanswer/integer_sqrt.R
#
# Binary search on the answer: search a range of candidate answers instead
# of an array, using a yes/no predicate that flips exactly once.
#
# Author: Animesh Kumar Dubey

#' Integer square root by binary search on the answer.
#'
#' "Binary search on the answer": we never search an array; we search the
#' range of possible answers [0, n] for the largest r with r * r <= n.
#' The predicate r * r <= n is TRUE then FALSE as r grows, which is all
#' binary search needs. O(log n).
#'
#' @param n A non-negative whole number.
#' @return floor(sqrt(n)) as a number.
#' @examples
#' integer_sqrt(17)  # 4
integer_sqrt <- function(n) {
  if (!is.numeric(n) || length(n) != 1L || is.na(n) || n < 0 || n != floor(n)) {
    raise_value_error("integer_sqrt needs a single non-negative whole number")
  }
  lo <- 0
  hi <- n
  # Invariant: lo * lo <= n, and every r > hi has r * r > n.
  while (lo < hi) {
    mid <- lo + (hi - lo + 1) %/% 2  # round up so `lo <- mid` always makes progress
    if (mid * mid <= n) lo <- mid else hi <- mid - 1
  }
  lo
}

# ---- Demo -------------------------------------------------------------------

#' Demo: integer_sqrt, ship_within_days and min_eating_speed search a monotone yes/no answer.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript algorithms/searching/binarysearchonanswer/integer_sqrt.R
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

    cat("== Binary search on the answer ==\n")
    show("integer_sqrt(17)", integer_sqrt(17))
    show("integer_sqrt(16)", integer_sqrt(16))
    # Smallest capacity whose "can ship in time?" answer flips from no to yes.
    show("ship_within_days(1..10, 5)", ship_within_days(1:10, 5))
    show("min_eating_speed(c(3, 6, 7, 11), 8)", min_eating_speed(c(3, 6, 7, 11), 8))
    show("integer_sqrt(0)", integer_sqrt(0))                  # edge case
    show("ship_within_days(c(1, 2), 0)", ship_within_days(c(1, 2), 0))  # error path
    show("integer_sqrt(-4)", integer_sqrt(-4))                # error path
  })
}
