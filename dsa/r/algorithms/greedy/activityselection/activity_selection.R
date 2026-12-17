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
