# algorithms/twopointers/containerwithmostwater/max_area.R
#
# Two-pointer technique: two indices walk through the data (often from both
# ends towards each other) so that each step discards candidates that can
# never be the answer, turning an O(n^2) "try every pair" search into O(n).
#
# Author: Animesh Kumar Dubey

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
