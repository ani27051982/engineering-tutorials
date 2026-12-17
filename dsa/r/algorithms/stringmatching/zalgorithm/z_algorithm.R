# algorithms/stringmatching/zalgorithm/z_algorithm.R
#
# The Z-algorithm: for every position, how far the string matches its own
# prefix, in linear time thanks to the rightmost "Z-box" seen so far.
#
# Author: Animesh Kumar Dubey

#' Z-values of a vector of character codes (private helper).
#'
#' The work of [z_array()] on codes, so [z_search()] can reuse it.
#' Invariant: `[left, right)` (0-based) is the matching window that reaches
#' furthest right; inside it, `s[i..]` mirrors `s[i - left..]`, so `z[i]`
#' starts at `min(right - i, z[i - left])` and only characters beyond
#' `right` are ever compared again. O(n) time and space.
#'
#' @param codes Integer vector of character codes.
#' @return Numeric vector of Z-values, `z[1] = length(codes)`.
#' @keywords internal
more_z_values <- function(codes) {
  n <- length(codes)
  z <- numeric(n)
  if (n == 0L) return(z)
  z[1L] <- n                         # by definition: the whole string matches itself
  left <- 0
  right <- 0                         # 0-based, half-open [left, right)
  for (i in seq_len(n - 1L)) {       # 0-based i = 1..n-1, stored at z[i + 1]
    zi <- 0
    if (i < right) zi <- min(right - i, z[i - left + 1L])
    while (i + zi < n && codes[zi + 1L] == codes[i + zi + 1L]) zi <- zi + 1
    z[i + 1L] <- zi
    if (i + zi > right) {
      left <- i
      right <- i + zi
    }
  }
  z
}

#' Z-array of a string.
#'
#' `z[i]` (0-based `i`) = length of the longest common prefix of `s` and
#' `s[i..]`. By this definition `z[0] = nchar(s)` (some books set it to 0).
#' O(n) time and space.
#'
#' @param s A single string (ASCII).
#' @return Numeric vector of length `nchar(s)`; `numeric(0)` for `""`.
#' @examples
#' z_array("aabxaab")  # 7 1 0 0 3 1 0
z_array <- function(s) {
  if (!is.character(s) || length(s) != 1L || is.na(s)) raise_value_error("s must be a single string")
  more_z_values(utf8ToInt(s))
}

#' All start positions of `pattern` in `text`, with the Z-algorithm.
#'
#' Compute the Z-values of `pattern + text`; the text position `j` (0-based)
#' sits at combined position `m + j`, and a match starts there exactly when
#' `z >= m`. No separator character is used: a separator such as `"$"` could
#' occur in the text, and comparing with `>= m` already stops a prefix match
#' from "counting" beyond the pattern.
#' O(n + m) time and space. Same contract as [naive_search()].
#'
#' @param text,pattern Single strings (ASCII); `pattern` must not be empty.
#' @return Numeric vector of 0-based start positions, ascending.
#'   `tutorial_value_error` for an empty pattern.
#' @examples
#' z_search("banana", "a")  # 1 3 5
z_search <- function(text, pattern) {
  if (!is.character(text) || length(text) != 1L || is.na(text) ||
      !is.character(pattern) || length(pattern) != 1L || is.na(pattern)) {
    raise_value_error("text and pattern must be single strings")
  }
  if (!nzchar(pattern)) raise_value_error("pattern must not be empty")
  pt <- utf8ToInt(pattern)
  tx <- utf8ToInt(text)
  m <- length(pt)
  n <- length(tx)
  if (m > n) return(numeric(0))
  z <- more_z_values(c(pt, tx))
  starts <- 0:(n - m)                  # 0-based text positions that leave room for m characters
  starts[z[m + starts + 1L] >= m] + 0  # + 0: return doubles, like the other searches
}
