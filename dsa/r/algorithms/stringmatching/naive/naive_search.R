# algorithms/stringmatching/naive/naive_search.R
#
# Naive (brute-force) string search: try the pattern at every alignment.
#
# All four search lessons (naive, kmp, rabinkarp, zalgorithm) share one
# contract: every 0-based start position where `pattern` occurs in `text`,
# ascending, overlapping matches included; `numeric(0)` when the pattern is
# longer than the text; an empty pattern is an error.
#
# Author: Animesh Kumar Dubey

#' All start positions of `pattern` in `text`, by trying every alignment.
#'
#' For each start `i = 0..n-m` compare the `m` pattern characters with the
#' text window. The last alignment is `n - m` itself: stopping at `i < n - m`
#' misses a match at the very end (e.g. when the pattern is the whole text).
#' Characters are compared by code, so the search is case-sensitive.
#' O(n * m) time in the worst case (`"aaaa...a"` / `"aa...ab"`), O(1) extra
#' space besides the codes.
#'
#' @param text,pattern Single strings (ASCII); `pattern` must not be empty.
#' @return Numeric vector of 0-based start positions, ascending.
#'   `tutorial_value_error` for an empty pattern.
#' @examples
#' naive_search("aaaaa", "aa")  # 0 1 2 3
naive_search <- function(text, pattern) {
  if (!is.character(text) || length(text) != 1L || is.na(text) ||
      !is.character(pattern) || length(pattern) != 1L || is.na(pattern)) {
    raise_value_error("text and pattern must be single strings")
  }
  if (!nzchar(pattern)) raise_value_error("pattern must not be empty")
  tx <- utf8ToInt(text)
  pt <- utf8ToInt(pattern)
  n <- length(tx)
  m <- length(pt)
  found <- numeric(0)
  if (m > n) return(found)
  for (i in 0:(n - m)) {                 # 0-based start; includes n - m
    j <- 1L
    while (j <= m && tx[i + j] == pt[j]) j <- j + 1L
    if (j > m) found <- c(found, i)
  }
  found
}
