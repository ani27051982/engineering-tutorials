# algorithms/backtracking/permutations/permutations.R
#
# All permutations of a vector by backtracking with a `used` array.
#
# Author: Animesh Kumar Dubey

#' All orderings of `items`, by backtracking over unused positions.
#'
#' `go()` extends the current arrangement with every position not used yet,
#' in increasing position order, recurses, then undoes the choice (marks the
#' position unused again). Because positions are tried in increasing order,
#' the output is the lexicographic order of the POSITION sequences: for
#' sorted distinct input that is ordinary lexicographic order, and
#' `c(3, 1, 2)` starts with `c(3, 1, 2), c(3, 2, 1), c(1, 3, 2)`.
#' Equal values are not merged (`c(1, 1, 2)` gives 6 vectors); the input is
#' not sorted first. (Swap-based generation yields a different order.)
#' O(n * n!) time (n! leaves, each copied in O(n)), O(n) recursion depth.
#'
#' @param items An atomic vector (numbers or strings) or a list of single values.
#' @return List of n! vectors; `list(items[0])` (one empty arrangement) for
#'   empty input. `tutorial_value_error` for NA or non-atomic input.
#' @examples
#' permutations(c(1, 2, 3))  # 1 2 3, 1 3 2, 2 1 3, 2 3 1, 3 1 2, 3 2 1
permutations <- function(items) {
  if (is.list(items)) items <- unlist(items)
  if (is.null(items)) items <- numeric(0)
  if (!is.atomic(items) || anyNA(items)) raise_value_error("items must be an atomic vector without NA")
  if (is.numeric(items)) items <- as.numeric(items)
  n <- length(items)
  used <- logical(n)
  current <- integer(0)          # positions chosen so far
  out <- list()
  go <- function() {
    if (length(current) == n) {
      out[[length(out) + 1L]] <<- items[current]   # a new vector: a copy, not a live reference
      return(invisible(NULL))
    }
    for (i in seq_len(n)) {
      if (used[i]) next
      used[i] <<- TRUE
      current <<- c(current, i)
      go()
      current <<- current[-length(current)]         # undo the choice
      used[i] <<- FALSE
    }
  }
  go()
  out
}

# ---- Demo -------------------------------------------------------------------

#' Demo: every ordering of a few items, numbers and strings.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript algorithms/backtracking/permutations/permutations.R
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

    cat("== Permutations ==\n")
    show("permutations(c(1, 2, 3))", permutations(c(1, 2, 3)))
    show("permutations(c(\"a\", \"b\"))", permutations(c("a", "b")))
    show("length(permutations(1:5))", length(permutations(1:5)))  # 5! = 120
    show("permutations(numeric(0))", permutations(numeric(0)))    # edge case: one empty ordering
    show("permutations(c(1, NA))", permutations(c(1, NA)))        # error path
  })
}
