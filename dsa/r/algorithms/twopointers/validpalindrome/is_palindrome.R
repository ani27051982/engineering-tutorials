# algorithms/twopointers/validpalindrome/is_palindrome.R
#
# Two-pointer technique: two indices walk through the data (often from both
# ends towards each other) so that each step discards candidates that can
# never be the answer, turning an O(n^2) "try every pair" search into O(n).
#
# Author: Animesh Kumar Dubey

#' Whether `text` reads the same backwards, ignoring case and punctuation.
#'
#' Only ASCII letters and digits count. Pointers move inwards from both ends,
#' skipping other characters. O(n) time, O(n) for splitting into characters.
#'
#' @param text A single string.
#' @return TRUE or FALSE (the empty string is a palindrome).
#' @examples
#' is_palindrome("A man, a plan, a canal: Panama")  # TRUE
is_palindrome <- function(text) {
  if (!is.character(text) || length(text) != 1L) raise_value_error("text must be a single string")
  chars <- strsplit(tolower(text), "")[[1]]
  # `useBytes = TRUE` with an explicit ASCII class: non-ASCII letters such
  # as "é" are ignored, matching the other languages.
  keep <- grepl("^[a-z0-9]$", chars, useBytes = TRUE)
  i <- 1L
  j <- length(chars)
  while (i < j) {
    if (!keep[i]) { i <- i + 1L; next }
    if (!keep[j]) { j <- j - 1L; next }
    if (chars[i] != chars[j]) return(FALSE)
    i <- i + 1L
    j <- j - 1L
  }
  TRUE
}
