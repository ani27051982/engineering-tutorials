# common/equality.R
#
# Value equality used by search-style methods (index_of, find, remove).
#
# Why not just `==`? R's `==` is vectorised and returns NA or a vector for
# NULL, lists or length-0 inputs, which would break `if`. Why not just
# `identical()`? Because identical(1L, 1) is FALSE: the JSON fixtures give us
# integers while arithmetic in R produces doubles, and both mean "the number 1".
#
# Author: Animesh Kumar Dubey

#' Compare two stored values the way a learner expects.
#'
#' Numbers compare by value (so 1L equals 1.0); everything else must be
#' `identical()`.
#'
#' @param a,b Values to compare.
#' @return A single TRUE or FALSE.
values_equal <- function(a, b) {
  if (is.numeric(a) && is.numeric(b) && length(a) == 1L && length(b) == 1L) {
    return(isTRUE(a == b))
  }
  identical(a, b)
}
