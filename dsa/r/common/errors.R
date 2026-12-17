# common/errors.R
#
# Classed error conditions shared by every topic.
#
# Why classed conditions instead of a bare stop("message")?
# A caller (or a test) can then react to the *kind* of failure with
# tryCatch(..., tutorial_index_error = function(e) ...) or
# testthat::expect_error(expr, class = "tutorial_empty_error") instead of
# matching on message text, which is fragile and may be translated.
# Every class also inherits from "tutorial_error", "error" and "condition",
# so a plain tryCatch(error = ...) still catches it.
#
# Author: Animesh Kumar Dubey

#' Signal a classed tutorial error.
#'
#' @param message Human-readable description of what went wrong.
#' @param subclass The specific condition class, e.g. "tutorial_index_error".
#' @return Never returns; always signals an error via `stop()`.
#' @keywords internal
raise_tutorial_error <- function(message, subclass) {
  stop(errorCondition(message, class = c(subclass, "tutorial_error"), call = NULL))
}

#' Signal that a position is outside the valid range.
#'
#' @param index The offending (0-based) index.
#' @param size The current number of elements.
#' @param upper_inclusive TRUE when `size` itself is a valid position (insert).
#' @return Never returns.
raise_index_error <- function(index, size, upper_inclusive = FALSE) {
  upper <- if (upper_inclusive) size else size - 1
  raise_tutorial_error(
    sprintf("index %s out of range [0, %s]", format(index), format(upper)),
    "tutorial_index_error"
  )
}

#' Signal that an operation needs at least one element.
#'
#' @param what Name of the operation, used in the message (e.g. "pop").
#' @return Never returns.
raise_empty_error <- function(what) {
  raise_tutorial_error(sprintf("cannot %s: the collection is empty", what), "tutorial_empty_error")
}

#' Signal that an argument has the wrong type or an invalid value.
#'
#' @param message Description of the invalid argument.
#' @return Never returns.
raise_value_error <- function(message) {
  raise_tutorial_error(message, "tutorial_value_error")
}

#' Check that `index` is a single whole number in `[0, upper]`.
#'
#' All public APIs in this folder use **0-based** positions so that the shared
#' JSON fixtures (and the lessons in the other five languages) read the same.
#' Internally we add 1 before touching an R vector or list.
#'
#' @param index Candidate position.
#' @param size Current number of elements.
#' @param upper_inclusive TRUE when `size` is itself allowed (used by insert).
#' @return `index` as an integer, invisibly valid; signals an error otherwise.
check_index <- function(index, size, upper_inclusive = FALSE) {
  if (!is.numeric(index) || length(index) != 1 || is.na(index) || index != floor(index)) {
    raise_value_error("index must be a single whole number")
  }
  upper <- if (upper_inclusive) size else size - 1
  if (index < 0 || index > upper) raise_index_error(index, size, upper_inclusive)
  as.integer(index)
}
