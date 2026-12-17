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
#
# Author: Animesh Kumar Dubey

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

#' Counting sort of records by a whole-number key (stable).
#'
#' The textbook stable version: count each key (offset by the minimum), turn
#' the counts into prefix sums (the LAST slot of each key's range), then walk
#' the input RIGHT TO LEFT, putting each record into its key's last free slot.
#' Walking right to left is what keeps equal keys in input order; walking
#' left to right with end slots would reverse them. O(n + k) time and space,
#' k = max - min + 1.
#'
#' @param records List of records.
#' @param key Function returning a record's whole-number key (default: first field).
#' @return The records, reordered, as a new list.
#' @examples
#' counting_sort_by_key(list(list(3, "a"), list(1, "b"), list(3, "c")))  # (1,b) (3,a) (3,c)
counting_sort_by_key <- function(records, key = core_first_field) {
  keys <- core_sort_keys(records, key, whole = TRUE)
  n <- length(keys)
  if (n == 0L) return(list())
  low <- min(keys)
  counts <- integer(max(keys) - low + 1)
  for (k in keys) counts[k - low + 1] <- counts[k - low + 1] + 1L
  slot_end <- cumsum(counts)  # slot_end[b] = last output slot for key b + low - 1
  pos <- integer(n)
  for (i in n:1) {
    b <- keys[i] - low + 1
    pos[slot_end[b]] <- i
    slot_end[b] <- slot_end[b] - 1L
  }
  as.list(records)[pos]
}
