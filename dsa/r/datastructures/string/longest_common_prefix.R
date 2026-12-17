# datastructures/string/longest_common_prefix.R
#
# Author: Animesh Kumar Dubey

#' Longest prefix shared by every string in a list (case-sensitive).
#'
#' How ("vertical scanning"): compare the strings column by column, i.e.
#' first characters, then second characters, ..., and stop at the first
#' column where a string ends or two characters differ. The prefix can never
#' be longer than the shortest string.
#'
#' Complexity: O(S) in the worst case, S = total number of characters;
#' it stops at the first mismatching column.
#'
#' @param strings A character vector or a list of single strings.
#' @return A single string; "" for an empty list or when nothing is shared.
#' @examples
#' longest_common_prefix(c("flower", "flow", "flight"))   # "fl"
#' longest_common_prefix(character(0))                     # ""
longest_common_prefix <- function(strings) {
  if (is.list(strings)) strings <- vapply(strings, ds_check_string, character(1), name = "every element")
  if (length(strings) == 0L) return("")
  if (!is.character(strings) || anyNA(strings)) raise_value_error("strings must be a character vector without NA")
  shortest <- min(nchar(strings))
  for (col in seq_len(shortest)) {
    column <- substr(strings, col, col)   # the col-th character of every string
    if (any(column != column[1L])) return(substr(strings[1L], 1L, col - 1L))
  }
  substr(strings[1L], 1L, shortest)
}
