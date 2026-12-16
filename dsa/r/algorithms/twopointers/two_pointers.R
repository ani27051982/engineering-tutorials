# algorithms/twopointers/two_pointers.R
#
# Two-pointer technique: two indices walk through an array (often from both
# ends towards each other) so that each step discards candidates that can
# never be the answer. This turns many O(n^2) "try every pair" problems
# into a single O(n) pass.
#
# Positions in results are 0-based to match the shared fixtures.

#' Indices of two values in a sorted vector that add up to `target`.
#'
#' If a[i] + a[j] is too small, no pair using a[i] with anything left of j
#' can be big enough, so i moves right; if too big, j moves left. O(n).
#'
#' @param sorted Numeric vector sorted ascending.
#' @param target Wanted sum.
#' @return `c(i, j)` (0-based, i < j) for the first pair found, or `integer(0)`.
#' @examples
#' pair_sum(c(1, 2, 4, 7, 11, 15), 15)  # 2 4
pair_sum <- function(sorted, target) {
  a <- as_numeric_vector(sorted, "sorted")
  i <- 1L
  j <- length(a)
  while (i < j) {
    s <- a[i] + a[j]
    if (s == target) return(c(i - 1L, j - 1L))
    if (s < target) i <- i + 1L else j <- j - 1L
  }
  integer(0)
}

#' Distinct values of a sorted vector, as a new vector.
#'
#' A "write" pointer marks the end of the distinct prefix; a "read" pointer
#' scans ahead and copies a value only when it differs from the last one
#' written. Duplicates are adjacent because the input is sorted. O(n).
#'
#' @param sorted Numeric vector sorted ascending.
#' @return New numeric vector without repeats (the input is unchanged).
#' @examples
#' remove_duplicates(c(1, 1, 2, 3, 3))  # 1 2 3
remove_duplicates <- function(sorted) {
  a <- as_numeric_vector(sorted, "sorted")
  if (length(a) == 0L) return(numeric(0))
  write <- 1L
  for (read in seq_along(a)[-1]) {
    if (a[read] != a[write]) {
      write <- write + 1L
      a[write] <- a[read]  # `a` is our own copy (R is copy-on-modify)
    }
  }
  as.numeric(a[seq_len(write)])
}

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

#' Container with most water.
#'
#' Width shrinks with every step, so the only hope of a bigger area is a
#' taller short side: always move the pointer at the SHORTER line (moving
#' the taller one can never help). O(n).
#'
#' @param heights Non-negative numeric vector of line heights.
#' @return Largest area (j - i) * min(h[i], h[j]); 0 for fewer than 2 lines.
#' @examples
#' max_area(c(1, 8, 6, 2, 5, 4, 8, 3, 7))  # 49
max_area <- function(heights) {
  h <- as_numeric_vector(heights, "heights")
  i <- 1L
  j <- length(h)
  best <- 0
  while (i < j) {
    best <- max(best, (j - i) * min(h[i], h[j]))
    if (h[i] < h[j]) i <- i + 1L else j <- j - 1L
  }
  best
}
