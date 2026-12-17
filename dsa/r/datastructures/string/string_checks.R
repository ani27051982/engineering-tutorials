# datastructures/string/string_checks.R
#
# Input check shared by the string lessons in this folder.
#
# Author: Animesh Kumar Dubey

#' Check that an argument is one string (a length-1 character vector, not NA).
#'
#' R has no separate "string" type: "abc" is a character vector of length 1,
#' and c("a", "b") would silently vectorise most string functions. Checking
#' up front gives a clear error instead.
#'
#' @param s Candidate value.
#' @param name Argument name for the error message.
#' @return `s`, unchanged; `tutorial_value_error` otherwise.
ds_check_string <- function(s, name = "s") {
  if (!is.character(s) || length(s) != 1L || is.na(s)) raise_value_error(sprintf("%s must be a single string", name))
  s
}

#' Split a string into its characters.
#'
#' @param s A single string.
#' @return A character vector with one element per character (`character(0)` for "").
ds_string_chars <- function(s) strsplit(s, "", fixed = TRUE)[[1L]]
