# algorithms/backtracking/subsets/subsets.R
#
# The power set by backtracking (pre-order). Compare with
# ../../bitmanipulation/bitmasksubsets, which lists the same subsets in mask order.
#
# Author: Animesh Kumar Dubey

#' All 2^n subsets of `items`, in backtracking pre-order.
#'
#' `go(start)`: first record the current subset (every node of the search
#' tree is an answer, not only the leaves), then for each position
#' `i = start..n` add `items[i]`, recurse with `go(i + 1)` and remove it again.
#' Starting at `i + 1` means positions are only ever added in increasing
#' order, so no subset appears twice. `c(1, 2, 3)` gives
#' `(), (1), (1 2), (1 2 3), (1 3), (2), (2 3), (3)`.
#' Elements keep their input order; equal values are not merged.
#' O(n * 2^n) time, O(n) recursion depth.
#'
#' @param items An atomic vector (numbers or strings) or a list of single values.
#' @return List of 2^n vectors, starting with the empty one.
#'   `tutorial_value_error` for NA or non-atomic input.
#' @examples
#' subsets(c(1, 2))  # numeric(0), 1, c(1, 2), 2
subsets <- function(items) {
  if (is.list(items)) items <- unlist(items)
  if (is.null(items)) items <- numeric(0)
  if (!is.atomic(items) || anyNA(items)) raise_value_error("items must be an atomic vector without NA")
  if (is.numeric(items)) items <- as.numeric(items)
  n <- length(items)
  current <- integer(0)          # positions in the current subset
  out <- list()
  go <- function(start) {
    out[[length(out) + 1L]] <<- items[current]     # emit at EVERY node (pre-order)
    for (i in seq_len(n - start + 1L) + start - 1L) {   # i = start..n (empty when start > n)
      current <<- c(current, i)
      go(i + 1L)
      current <<- current[-length(current)]         # undo
    }
  }
  go(1L)
  out
}

# ---- Demo -------------------------------------------------------------------

#' Demo: the power set by backtracking (include / exclude each item).
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript algorithms/backtracking/subsets/subsets.R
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

    cat("== Subsets ==\n")
    show("subsets(c(1, 2, 3))", subsets(c(1, 2, 3)))
    show("subsets(c(\"x\", \"y\"))", subsets(c("x", "y")))
    show("length(subsets(1:10))", length(subsets(1:10)))  # 2^10
    show("subsets(numeric(0))", subsets(numeric(0)))       # edge case: only the empty set
    show("subsets(c(1, NA))", subsets(c(1, NA)))           # error path
  })
}
