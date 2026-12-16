# algorithms/sorting/countingsort/counting_sort.R
#
# Counting sort: count each whole-number value, then write the values back
# in order. No comparisons.
#
# Contract shared by every sort in algorithms/sorting (see ../README.md):
#   * input: a numeric vector (or a list of numbers) without NA
#   * output: a NEW numeric vector in ascending order
#   * the input is never modified (R arguments are copy-on-modify, so writing
#     into the local copy can never reach the caller's vector)

#' Counting sort for whole numbers.
#'
#' Counts how often each value occurs, then writes the values back in order.
#' No comparisons, so it beats the O(n log n) bound: O(n + k) time and O(k)
#' space, where k = max - min + 1. Only sensible when k is not much larger
#' than n (ages, scores, small ids).
#'
#' @param xs Numeric vector of whole numbers.
#' @return A new sorted numeric vector.
#' @examples
#' counting_sort(c(3, -1, 3, 0))  # -1 0 3 3
counting_sort <- function(xs) {
  a <- as_numeric_vector(xs, "sort input")
  if (length(a) <= 1L) return(a)
  if (any(a != floor(a))) raise_value_error("counting_sort needs whole numbers")
  low <- min(a)
  counts <- integer(max(a) - low + 1)
  # Shift by `low` so negative values map to valid (1-based) buckets.
  for (x in a) counts[x - low + 1] <- counts[x - low + 1] + 1L
  out <- numeric(length(a))
  k <- 0L
  for (bucket in seq_along(counts)) {
    for (rep in seq_len(counts[bucket])) {
      k <- k + 1L
      out[k] <- bucket - 1 + low
    }
  }
  out
}
