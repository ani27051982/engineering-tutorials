# algorithms/greedy/activityselection/activity_selection.R
#
# Activity selection: the classic "earliest finish first" greedy.
#
# Author: Animesh Kumar Dubey

#' Turn activities into two numeric vectors (private helper).
#'
#' Accepts a list of `c(start, finish)` pairs (the fixture shape) or a
#' two-column matrix with one activity per row.
#'
#' @param activities Candidate input.
#' @return `list(start = , finish = )`, both numeric vectors.
#' @keywords internal
more_activity_columns <- function(activities) {
  if (is.matrix(activities)) {
    if (ncol(activities) != 2L || !is.numeric(activities) || anyNA(activities)) {
      raise_value_error("activities matrix must have two numeric columns: start, finish")
    }
    return(list(start = as.numeric(activities[, 1]), finish = as.numeric(activities[, 2])))
  }
  if (!is.list(activities)) raise_value_error("activities must be a list of c(start, finish) pairs")
  pairs <- lapply(activities, unlist)
  ok <- vapply(pairs, function(p) is.numeric(p) && length(p) == 2L && !anyNA(p), logical(1))
  if (!all(ok)) raise_value_error("every activity must be a pair c(start, finish)")
  list(start = vapply(pairs, `[`, numeric(1), 1L), finish = vapply(pairs, `[`, numeric(1), 2L))
}

#' Maximum set of mutually compatible activities, earliest finish first.
#'
#' Greedy choice: among the activities that still fit, the one that FINISHES
#' first leaves the most room for the rest. Exchange argument: any optimal
#' schedule can swap its first activity for the earliest-finishing one
#' without losing a slot, so the greedy pick is always safe.
#'
#' Steps: sort the positions by `(finish, start, index)` (a total order, so
#' the answer is unique), then walk them and take every activity whose start
#' is `>=` the finish of the last one taken (touching intervals such as
#' `[1, 2]` and `[2, 3]` are compatible; the first activity is always taken).
#' Zero-length and negative-time activities are allowed.
#' O(n log n) time for the sort, O(n) space.
#'
#' @param activities List of `c(start, finish)` pairs, or a 2-column matrix.
#' @return 0-based ORIGINAL indices of the chosen activities in pick order
#'   (increasing finish time), as a numeric vector; `numeric(0)` for none.
#'   `tutorial_value_error` if any start is after its finish.
#' @examples
#' activity_selection(list(c(1, 4), c(3, 5), c(0, 6), c(5, 7)))  # 0 3
activity_selection <- function(activities) {
  cols <- more_activity_columns(activities)
  start <- cols$start
  finish <- cols$finish
  if (any(start > finish)) raise_value_error("an activity starts after it finishes")
  # order() is stable and takes several keys: finish, then start, then index.
  by_finish <- order(finish, start, seq_along(start))
  chosen <- numeric(0)
  last_finish <- -Inf
  for (i in by_finish) {
    if (start[i] >= last_finish) {
      chosen <- c(chosen, i - 1)   # report the 0-based original index
      last_finish <- finish[i]
    }
  }
  chosen
}

# ---- Demo -------------------------------------------------------------------

#' Demo: picking the most non-overlapping activities by earliest finish.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript algorithms/greedy/activityselection/activity_selection.R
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

    cat("== Activity selection ==\n")
    acts <- list(c(1, 4), c(3, 5), c(0, 6), c(5, 7), c(8, 11))
    show("activity_selection(5 activities)", activity_selection(acts))
    show("activity_selection([1,2], [2,3])", activity_selection(rbind(c(1, 2), c(2, 3))))  # touching is fine
    show("activity_selection(list())", activity_selection(list()))                         # edge case
    show("activity_selection([5, 1])", activity_selection(list(c(5, 1))))                  # error path
  })
}
