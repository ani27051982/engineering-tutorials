# algorithms/bitmanipulation/bitmasksubsets/bitmask_subsets.R
#
# The power set by counting: the numbers 0 .. 2^n - 1 written in binary are
# exactly the n-bit membership masks. Compare with ../../backtracking/subsets,
# which lists the same subsets in a different order.
#
# Author: Animesh Kumar Dubey

#' All subsets of `items`, in bit-mask order.
#'
#' For `mask = 0, 1, ..., 2^n - 1` (the last mask, all bits set, is the full
#' set: stopping before it is a classic off-by-one), the subset holds
#' `items[i]` for every set bit `i` (bit 0 = first item), listed in index
#' order. `c(1, 2, 3)` gives `(), (1), (2), (1 2), (3), (1 3), (2 3), (1 2 3)`.
#' Equal values are not merged.
#' O(n * 2^n) time and output size. At most 20 items (2^20 ~ 1 million
#' subsets), checked before anything is generated.
#'
#' @param items An atomic vector (numbers or strings) or a list of single values.
#' @return List of 2^n vectors, starting with the empty one.
#'   `tutorial_value_error` for more than 20 items.
#' @examples
#' bitmask_subsets(c(1, 2))  # numeric(0), 1, 2, c(1, 2)
bitmask_subsets <- function(items) {
  if (is.list(items)) items <- unlist(items)
  if (is.null(items)) items <- numeric(0)
  if (!is.atomic(items) || anyNA(items)) raise_value_error("items must be an atomic vector without NA")
  if (is.numeric(items)) items <- as.numeric(items)
  n <- length(items)
  if (n > 20L) raise_value_error("bitmask_subsets takes at most 20 items")
  bit <- as.integer(2^(seq_len(n) - 1L))   # bit[i] = 1 << (i - 1)
  lapply(seq_len(2^n) - 1L, function(mask) items[bitwAnd(mask, bit) != 0L])
}

# ---- Demo -------------------------------------------------------------------

#' Demo: the power set in mask order: bit i of the mask picks item i.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript algorithms/bitmanipulation/bitmasksubsets/bitmask_subsets.R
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

    cat("== Bitmask subsets ==\n")
    show("bitmask_subsets(c(1, 2, 3))", bitmask_subsets(c(1, 2, 3)))
    show("bitmask_subsets(c(\"a\", \"b\"))", bitmask_subsets(c("a", "b")))
    show("bitmask_subsets(numeric(0))", bitmask_subsets(numeric(0)))  # edge case
    show("bitmask_subsets(1:21)", bitmask_subsets(1:21))              # error path: over 20 items
  })
}
