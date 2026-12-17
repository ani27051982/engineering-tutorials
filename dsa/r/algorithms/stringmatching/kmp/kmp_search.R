# algorithms/stringmatching/kmp/kmp_search.R
#
# Knuth-Morris-Pratt: after a mismatch, the prefix function tells how much of
# the pattern is still matched, so the text pointer never moves backwards.
#
# Author: Animesh Kumar Dubey

#' KMP prefix (failure) function of a string.
#'
#' `pi[i]` (0-based `i`) = length of the longest PROPER prefix of
#' `pattern[0..i]` that is also a suffix of it; `pi[0] = 0` (some books
#' use -1, which must not leak into this output). Built incrementally: `k`
#' is the current border length; on a mismatch fall back to `pi[k - 1]`
#' (the next shorter border) until the next character extends it or `k = 0`.
#' O(m) time (k rises by at most 1 per step, so it can fall at most m
#' times in total), O(m) space.
#'
#' @param pattern A single string.
#' @return Numeric vector of length `nchar(pattern)`; `numeric(0)` for `""`.
#' @examples
#' prefix_function("ababaca")  # 0 0 1 2 3 0 1
prefix_function <- function(pattern) {
  if (!is.character(pattern) || length(pattern) != 1L || is.na(pattern)) {
    raise_value_error("pattern must be a single string")
  }
  p <- utf8ToInt(pattern)
  m <- length(p)
  pi <- numeric(m)
  k <- 0
  for (i in seq_len(m)[-1L]) {          # R position i = 0-based i - 1
    while (k > 0 && p[i] != p[k + 1]) k <- pi[k]
    if (p[i] == p[k + 1]) k <- k + 1
    pi[i] <- k
  }
  pi
}

#' All start positions of `pattern` in `text`, by Knuth-Morris-Pratt.
#'
#' Scan the text once with `k` = number of pattern characters matched so
#' far. On a mismatch, fall back `k = pi[k - 1]` instead of restarting; on a
#' full match report `i - m + 1` and fall back `k = pi[m - 1]`, NOT to 0,
#' so overlapping matches (`"aa"` in `"aaaaa"`) are still found.
#' O(n + m) time, O(m) space. Same contract as [naive_search()].
#'
#' @param text,pattern Single strings (ASCII); `pattern` must not be empty.
#' @return Numeric vector of 0-based start positions, ascending.
#'   `tutorial_value_error` for an empty pattern.
#' @examples
#' kmp_search("abracadabra", "abra")  # 0 7
kmp_search <- function(text, pattern) {
  if (!is.character(text) || length(text) != 1L || is.na(text) ||
      !is.character(pattern) || length(pattern) != 1L || is.na(pattern)) {
    raise_value_error("text and pattern must be single strings")
  }
  if (!nzchar(pattern)) raise_value_error("pattern must not be empty")
  tx <- utf8ToInt(text)
  p <- utf8ToInt(pattern)
  m <- length(p)
  pi <- prefix_function(pattern)
  found <- numeric(0)
  k <- 0
  for (i in seq_along(tx)) {
    while (k > 0 && tx[i] != p[k + 1]) k <- pi[k]
    if (tx[i] == p[k + 1]) k <- k + 1
    if (k == m) {
      found <- c(found, i - m)           # R position i is 0-based i - 1; start = (i - 1) - m + 1
      k <- pi[m]                          # keep the border: overlaps are found
    }
  }
  found
}
