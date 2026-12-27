# algorithms/dynamicprogramming/knapsack/knapsack.R
#
# 0/1 knapsack, bottom-up dynamic programming on a 1-D table.
#
# R note on numbers: R integers are 32-bit (max about 2.1e9), so results are
# doubles. Doubles represent every whole number up to 2^53 exactly.
#
# Author: Animesh Kumar Dubey

#' 0/1 knapsack: best total value within a weight capacity.
#'
#' dp[c] = best value with capacity c using the items seen so far. Capacity
#' is walked DOWNWARDS for each item so dp[c - w] still means "without this
#' item"; walking upwards would let one item be taken twice (that is the
#' unbounded knapsack). O(n * capacity) time, O(capacity) space.
#'
#' @param weights Positive whole item weights.
#' @param values Item values (same length as `weights`).
#' @param capacity Non-negative whole capacity.
#' @return Maximum total value as a double; `tutorial_value_error` if it is above
#'   2^53 - 1, where doubles start to round.
#' @examples
#' knapsack(c(1, 3, 4, 5), c(1, 4, 5, 7), 7)  # 9
knapsack <- function(weights, values, capacity) {
  weights <- unlist(weights)
  values <- unlist(values)
  capacity <- as_whole_count(capacity, "capacity")
  if (length(weights) != length(values)) raise_value_error("weights and values must have the same length")
  dp <- numeric(capacity + 1)  # dp[c + 1] answers capacity c
  for (k in seq_along(weights)) {
    w <- weights[k]
    if (w > capacity) next
    for (c in seq(capacity, w, by = -1)) {
      dp[c + 1] <- max(dp[c + 1], dp[c - w + 1] + values[k])
    }
  }
  require_exact(dp[capacity + 1], "the best total")
}

# ---- Demo -------------------------------------------------------------------

#' Demo: the best total value when each item can be taken at most once.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript algorithms/dynamicprogramming/knapsack/knapsack.R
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

    cat("== 0/1 knapsack ==\n")
    show("knapsack(w 1,3,4,5; v 1,4,5,7; cap 7)", knapsack(c(1, 3, 4, 5), c(1, 4, 5, 7), 7))
    show("knapsack(w 2; v 3; cap 10)", knapsack(c(2), c(3), 10))  # one copy only: 3, not 15
    show("knapsack(w 5; v 10; cap 4)", knapsack(c(5), c(10), 4))   # edge case: nothing fits
    show("knapsack(2 weights, 1 value)", knapsack(c(1, 2), c(3), 5))  # error path
  })
}
