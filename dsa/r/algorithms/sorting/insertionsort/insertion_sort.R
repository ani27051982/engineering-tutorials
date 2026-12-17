# algorithms/sorting/insertionsort/insertion_sort.R
#
# Insertion sort: grow a sorted prefix one element at a time.
#
# Contract shared by every sort in algorithms/sorting (see ../README.md):
#   * input: a numeric vector (or a list of numbers) without NA
#   * output: a NEW numeric vector in ascending order
#   * the input is never modified (R arguments are copy-on-modify, so writing
#     into the local copy can never reach the caller's vector)
#
# Author: Animesh Kumar Dubey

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

#' Insertion sort of records by a numeric key (stable).
#'
#' The same algorithm as `insertion_sort()`, run on the keys while each key's
#' original position travels with it; the records are then returned in the
#' order of those positions. Elements shift only past STRICTLY greater keys,
#' so records with equal keys keep their input order. O(n^2) time, O(n) best
#' case, O(n) extra space for the keys and positions.
#'
#' @param records List of records, e.g. `list(list(2, "a"), list(1, "b"))`.
#' @param key Function returning a record's numeric key (default: first field).
#' @return The records, reordered, as a new list.
#' @examples
#' insertion_sort_by_key(list(list(2, "x"), list(1, "y"), list(2, "z")))  # (1,y) (2,x) (2,z)
insertion_sort_by_key <- function(records, key = core_first_field) {
  keys <- core_sort_keys(records, key)
  pos <- seq_along(keys)
  for (i in seq_along(keys)[-1]) {
    k <- keys[i]
    p <- pos[i]
    j <- i - 1L
    while (j >= 1L && keys[j] > k) {  # strictly greater: equal keys stay put
      keys[j + 1L] <- keys[j]
      pos[j + 1L] <- pos[j]
      j <- j - 1L
    }
    keys[j + 1L] <- k
    pos[j + 1L] <- p
  }
  as.list(records)[pos]
}
