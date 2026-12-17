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
