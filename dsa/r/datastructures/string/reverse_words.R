# datastructures/string/reverse_words.R
#
# Author: Animesh Kumar Dubey

#' Reverse the order of the words in a string.
#'
#' A word is a maximal run of characters other than the space " " (only the
#' space separates words; a tab is part of a word). The result has the words
#' in reverse order joined by single spaces, with no leading or trailing
#' space: "  the sky  is " gives "is sky the".
#'
#' How: split on single spaces, drop the empty pieces that runs of spaces
#' (and leading/trailing spaces) leave behind, reverse, join. Forgetting to
#' drop the empty pieces is the classic bug: the output then keeps double spaces.
#'
#' Complexity: O(n) time and space.
#'
#' @param s A single string.
#' @return A single string.
#' @examples
#' reverse_words("the sky is blue")   # "blue is sky the"
reverse_words <- function(s) {
  ds_check_string(s)
  words <- strsplit(s, " ", fixed = TRUE)[[1L]]
  words <- words[nzchar(words)]
  paste(rev(words), collapse = " ")
}
