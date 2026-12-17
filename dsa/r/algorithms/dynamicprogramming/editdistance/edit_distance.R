# algorithms/dynamicprogramming/editdistance/edit_distance.R
#
# Levenshtein edit distance with two rolling rows of the DP table.
#
# Author: Animesh Kumar Dubey

#' Levenshtein distance between two strings.
#'
#' The fewest single-character edits (insert, delete, substitute; each costs
#' 1, no transpositions) that turn `a` into `b`. Case-sensitive: characters
#' are compared by their code, so "A" and "a" differ.
#'
#' Table: `d[i, j]` = distance between the first `i` characters of `a` and
#' the first `j` of `b`. Row 0 is `0..|b|` (insert everything) and column 0 is
#' `0..|a|` (delete everything); then
#' `d[i, j] = min(d[i-1, j] + 1, d[i, j-1] + 1, d[i-1, j-1] + (a_i != b_j))`.
#' Row `i` only reads row `i - 1`, so two vectors are enough.
#' O(|a| * |b|) time, O(|b|) extra space.
#'
#' @param a,b Single character strings.
#' @return The distance, as a double.
#' @examples
#' edit_distance("kitten", "sitting")  # 3
edit_distance <- function(a, b) {
  if (!is.character(a) || length(a) != 1L || is.na(a) ||
      !is.character(b) || length(b) != 1L || is.na(b)) {
    raise_value_error("edit_distance needs two single strings")
  }
  xs <- utf8ToInt(a)
  ys <- utf8ToInt(b)
  # prev[j + 1] holds d[i - 1, j]; R vectors start at 1, so column j lives at j + 1.
  prev <- as.numeric(0:length(ys))
  for (i in seq_along(xs)) {
    cur <- numeric(length(ys) + 1L)
    cur[1L] <- i                         # column 0: delete the first i characters
    for (j in seq_along(ys)) {
      substitute <- prev[j] + (xs[i] != ys[j])
      cur[j + 1L] <- min(prev[j + 1L] + 1, cur[j] + 1, substitute)
    }
    prev <- cur
  }
  prev[length(ys) + 1L]
}
