# algorithms/sorting/insertionsort/insertion_sort.R
#
# Insertion sort: grow a sorted prefix one element at a time.
#
# Contract shared by every sort in algorithms/sorting (see ../README.md):
#   * input: a numeric vector (or a list of numbers) without NA
#   * output: a NEW numeric vector in ascending order
#   * the input is never modified (R arguments are copy-on-modify, so writing
#     into the local copy can never reach the caller's vector)

#' Insertion sort.
#'
#' Grows a sorted prefix one element at a time, shifting larger elements one
#' place right to open a gap. Stable. O(n^2) time in general, O(n) when the
#' input is already (nearly) sorted, O(1) extra space. The best choice for
#' tiny or almost-sorted inputs.
#'
#' @param xs Numeric vector.
#' @return A new sorted numeric vector.
#' @examples
#' insertion_sort(c(3, 1, 2))  # 1 2 3
insertion_sort <- function(xs) {
  a <- as_numeric_vector(xs, "sort input")
  for (i in seq_along(a)[-1]) {
    key <- a[i]
    j <- i - 1L
    # Invariant: a[1..i-1] is sorted; slide `key` left until it fits.
    while (j >= 1L && a[j] > key) {
      a[j + 1L] <- a[j]
      j <- j - 1L
    }
    a[j + 1L] <- key
  }
  a
}
