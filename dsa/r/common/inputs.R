# common/inputs.R
#
# Input checking shared by the algorithm topics.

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
