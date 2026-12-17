# algorithms/twopointers/removeduplicates/remove_duplicates.R
#
# Two-pointer technique: two indices walk through the data (often from both
# ends towards each other) so that each step discards candidates that can
# never be the answer, turning an O(n^2) "try every pair" search into O(n).
#
# Author: Animesh Kumar Dubey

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
