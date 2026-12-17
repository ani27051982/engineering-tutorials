# algorithms/dynamicprogramming/longestcommonsubsequence/lcs.R
#
# Longest common subsequence length, bottom-up dynamic programming on a
# 2-D table.
#
# Author: Animesh Kumar Dubey

#' Length of the longest common subsequence of two strings.
#'
#' dp[i, j] = LCS of the first i chars of `a` and the first j chars of `b`:
#' equal last chars extend the diagonal, otherwise take the better of
#' dropping one char from either string. O(|a| * |b|) time and space.
#'
#' @param a,b Character strings.
#' @return The LCS length.
#' @examples
#' lcs("abcde", "ace")  # 3
lcs <- function(a, b) {
  if (!is.character(a) || !is.character(b) || length(a) != 1L || length(b) != 1L) {
    raise_value_error("lcs needs two single strings")
  }
  xs <- strsplit(a, "")[[1]]
  ys <- strsplit(b, "")[[1]]
  # Row/column 1 is the empty prefix, so dp[i + 1, j + 1] answers (i, j).
  dp <- matrix(0, nrow = length(xs) + 1, ncol = length(ys) + 1)
  for (i in seq_along(xs)) {
    for (j in seq_along(ys)) {
      dp[i + 1, j + 1] <- if (xs[i] == ys[j]) dp[i, j] + 1 else max(dp[i, j + 1], dp[i + 1, j])
    }
  }
  dp[length(xs) + 1, length(ys) + 1]
}
