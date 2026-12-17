# algorithms/sorting/bucketsort/bucket_sort.R
#
# Bucket sort: spread the values over n equal-width buckets covering
# [min, max], sort each (small) bucket, concatenate.
#
# Contract shared by every sort in algorithms/sorting (see ../README.md):
#   * input: a numeric vector (or a list of numbers) without NA
#   * output: a NEW numeric vector in ascending order
#   * the input is never modified (R arguments are copy-on-modify, so writing
#     into the local copy can never reach the caller's vector)
#
# Author: Animesh Kumar Dubey

#' Bucket sort with n buckets and insertion sort inside each bucket.
#'
#' The bucket of x (0-based) is `(x - min) * n %/% (max - min + 1)`. The
#' "+ 1" keeps the maximum in bucket n - 1 (dividing by `max - min` would
#' send it to bucket n, one past the end). The mapping is monotone, so every
#' value in bucket b is <= every value in bucket b + 1, and concatenating the
#' sorted buckets gives a sorted vector. Values are distributed in input order
#' and insertion sort (algorithms/sorting/insertionsort) is stable, so the
#' whole sort happens to be stable too.
#' O(n) expected time when values are spread evenly (about one per bucket),
#' O(n^2) worst case (everything in one bucket), O(n) extra space.
#' `(x - min) * n` exceeds 32 bits for wide ranges; R doubles are exact there.
#'
#' @param xs Numeric vector.
#' @return A new sorted numeric vector.
#' @examples
#' bucket_sort(c(29, 25, 3, 49, 9, 37, 21, 43))  # 3 9 21 25 29 37 43 49
bucket_sort <- function(xs) {
  a <- as_numeric_vector(xs, "sort input")
  n <- length(a)
  if (n <= 1L) return(a)
  low <- min(a)
  width <- max(a) - low + 1
  buckets <- vector("list", n)  # n empty (NULL) buckets
  for (x in a) {
    b <- ((x - low) * n) %/% width + 1  # parenthesised: %/% binds tighter than *
    buckets[[b]] <- c(buckets[[b]], x)  # buckets stay tiny on average
  }
  unlist(lapply(buckets, function(bucket) if (is.null(bucket)) numeric(0) else insertion_sort(bucket)))
}
