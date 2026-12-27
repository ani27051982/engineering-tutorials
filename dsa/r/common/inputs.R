# common/inputs.R
#
# Input checking (and one check of results) shared by the algorithm topics.
#
# Author: Animesh Kumar Dubey

#' Turn an algorithm input into a plain numeric vector, or fail clearly.
#'
#' Accepts a numeric vector or a list of single numbers (which is what
#' `jsonlite::fromJSON(simplifyVector = FALSE)` produces for a JSON array).
#' NULL and empty lists become `numeric(0)`. NA is rejected because every
#' comparison with NA is NA, which would break `if` deep inside an algorithm.
#'
#' @param xs Candidate input.
#' @param what Name used in the error message (e.g. "sort input").
#' @return A numeric vector.
as_numeric_vector <- function(xs, what = "input") {
  if (is.list(xs)) xs <- unlist(xs)
  if (is.null(xs)) return(numeric(0))
  if (!is.numeric(xs) || anyNA(xs)) {
    raise_value_error(sprintf("%s must be a numeric vector without NA", what))
  }
  as.numeric(xs)
}

#' Check a single non-negative whole number argument (a size, count or amount).
#'
#' Shared by the algorithm lessons that take a count such as `n`, `amount`
#' or `capacity`. Returning a double (not an integer) keeps arithmetic on the
#' result exact beyond R's 32-bit integer range.
#'
#' @param x Candidate value.
#' @param name Argument name for the error message.
#' @return `x` as a double; `tutorial_value_error` otherwise.
as_whole_count <- function(x, name) {
  if (!is.numeric(x) || length(x) != 1L || is.na(x) || x < 0 || x != floor(x)) {
    raise_value_error(sprintf("%s must be a single non-negative whole number", name))
  }
  as.numeric(x)
}

#' Check that whole-number results are still exact, or fail clearly.
#'
#' A double holds every whole number up to 2^53. Past that, sums and products
#' are rounded without a warning (unlike 32-bit integers, which become NA), so
#' a lesson whose values can grow that large passes them through this check.
#'
#' @param x Numeric vector or matrix of whole numbers.
#' @param what Name used in the error message (e.g. "the best total").
#' @return `x` unchanged; `tutorial_value_error` if any |x| is above 2^53 - 1.
require_exact <- function(x, what) {
  if (any(abs(x) > 2^53 - 1)) {
    raise_value_error(sprintf("%s is above 2^53 - 1, so a double cannot hold it exactly", what))
  }
  x
}
