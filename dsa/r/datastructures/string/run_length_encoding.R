# datastructures/string/run_length_encoding.R
#
# Run-length encoding: "aaabcc" <-> "3a1b2c". Every run is written as its
# length in decimal followed by the character, counts of 1 included, so the
# format is unambiguous: ([1-9][0-9]* non-digit)*. That is also why digits
# cannot be encoded: "3" followed by "a" would read as one count.
#
# Author: Animesh Kumar Dubey

#' Run-length encode a string: each run as decimal count + character.
#'
#' Base R's `rle()` finds the runs (it works on any vector, here the vector
#' of characters). A count of 1 is written too ("1b"), and counts above 9
#' take several digits ("12a").
#'
#' Complexity: O(n).
#'
#' @param s A single string without digits.
#' @return The encoded string; `tutorial_value_error` if `s` contains a digit.
#' @examples
#' rle_encode("aaabcc")   # "3a1b2c"
rle_encode <- function(s) {
  ds_check_string(s)
  if (grepl("[0-9]", s)) raise_value_error("rle_encode: digits cannot be encoded unambiguously")
  if (!nzchar(s)) return("")
  runs <- rle(ds_string_chars(s))
  paste0(runs$lengths, runs$values, collapse = "")
}

#' Decode a run-length encoded string.
#'
#' Reads the grammar `([1-9][0-9]* non-digit)*` left to right: a count
#' (one or more digits, not starting with 0), then the character to repeat.
#' Adjacent runs of the same character are fine ("2a1a" gives "aaa").
#'
#' Complexity: O(n + length of the output).
#'
#' @param s A single encoded string.
#' @return The decoded string; `tutorial_value_error` for a missing count,
#'   a count of 0 or with a leading zero, or digits at the end.
#' @examples
#' rle_decode("3a1b2c")   # "aaabcc"
#' rle_decode("12x")      # "xxxxxxxxxxxx"
rle_decode <- function(s) {
  ds_check_string(s)
  chars <- ds_string_chars(s)
  n <- length(chars)
  pieces <- character(0)
  i <- 1L
  while (i <= n) {
    start <- i
    while (i <= n && grepl("[0-9]", chars[i])) i <- i + 1L
    if (i == start) raise_value_error(sprintf("rle_decode: missing count before '%s'", chars[i]))
    if (chars[start] == "0") raise_value_error("rle_decode: a count cannot be 0 or start with 0")
    if (i > n) raise_value_error("rle_decode: digits at the end with no character to repeat")
    count <- as.numeric(paste0(chars[start:(i - 1L)], collapse = ""))
    pieces[length(pieces) + 1L] <- strrep(chars[i], count)
    i <- i + 1L
  }
  paste0(pieces, collapse = "")
}
