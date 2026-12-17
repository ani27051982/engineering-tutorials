# algorithms/searching/jumpsearch/jump_search.R
#
# Jump search: jump through a sorted vector in blocks of floor(sqrt(n)),
# then scan the one block that can hold the target.
#
# Positions in results are 0-based and -1 means "not found", exactly like
# the other five languages (see dsa/r/README.md).
#
# Author: Animesh Kumar Dubey

#' Jump search returning the LEFTMOST match.
#'
#' `step = floor(sqrt(n))`, computed exactly with `integer_sqrt()` from
#' binarysearchonanswer (no floating-point square root). Blocks are
#' `[prev, end)`; we jump while the LAST element of the current block,
#' `items[end - 1]`, is still below the target. Every block we jump over ends
#' below the target, so the first block whose last element is >= target is the
#' only place the leftmost copy can be. Then scan that block left to right,
#' stopping early at the first element greater than the target.
#' O(sqrt(n)) comparisons (at most sqrt(n) jumps plus one block), O(1) space.
#' Useful when jumping forward is cheap but stepping back is expensive.
#'
#' @param xs Numeric vector sorted ascending (duplicates allowed).
#' @param target Value to find.
#' @return 0-based index of the first occurrence, or -1.
#' @examples
#' jump_search(c(0, 1, 1, 2, 3, 5, 8, 13, 21), 1)  # 1
jump_search <- function(xs, target) {
  a <- as_numeric_vector(xs, "search input")
  if (!is.numeric(target) || length(target) != 1L || is.na(target)) raise_value_error("target must be a single number")
  n <- length(a)
  if (n == 0L) return(-1L)
  step <- integer_sqrt(n)  # >= 1 because n >= 1
  prev <- 0
  end <- step
  while (end < n && a[end] < target) {  # a[end] (1-based) is items[end - 1] (0-based)
    prev <- end
    end <- end + step
  }
  for (i in prev:(min(end, n) - 1)) {  # 0-based scan of the block [prev, min(end, n))
    if (a[i + 1] == target) return(i)
    if (a[i + 1] > target) return(-1L)
  }
  -1L
}

# ---- Demo -------------------------------------------------------------------

#' Demo: jumping sqrt(n) steps, then a linear scan back.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript algorithms/searching/jumpsearch/jump_search.R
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

    cat("== Jump search ==\n")
    xs <- c(0, 1, 1, 2, 3, 5, 8, 13, 21)
    show("jump_search(xs, 13)", jump_search(xs, 13))
    show("jump_search(xs, 1)", jump_search(xs, 1))  # first occurrence
    show("jump_search(xs, 4)", jump_search(xs, 4))
    show("jump_search(numeric(0), 4)", jump_search(numeric(0), 4))  # edge case
    show("jump_search(xs, c(1, 2))", jump_search(xs, c(1, 2)))      # error path
  })
}
