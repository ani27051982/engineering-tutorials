# algorithms/sorting/mergesort/merge_sort.R
#
# Merge sort (top-down): split, sort both halves, merge.
#
# Contract shared by every sort in algorithms/sorting (see ../README.md):
#   * input: a numeric vector (or a list of numbers) without NA
#   * output: a NEW numeric vector in ascending order
#   * the input is never modified (R arguments are copy-on-modify, so writing
#     into the local copy can never reach the caller's vector)
#
# Author: Animesh Kumar Dubey

#' Merge two already sorted vectors into one sorted vector.
#'
#' Takes from `left` on ties, which is what makes merge sort stable.
#'
#' @param left,right Sorted numeric vectors.
#' @return Sorted numeric vector of length `length(left) + length(right)`.
#' @keywords internal
merge_sorted <- function(left, right) {
  out <- numeric(length(left) + length(right))
  i <- 1L; j <- 1L; k <- 1L
  while (i <= length(left) && j <= length(right)) {
    if (left[i] <= right[j]) {
      out[k] <- left[i]; i <- i + 1L
    } else {
      out[k] <- right[j]; j <- j + 1L
    }
    k <- k + 1L
  }
  # One side is exhausted; copy what is left of the other in one go.
  if (i <= length(left)) out[k:length(out)] <- left[i:length(left)]
  if (j <= length(right)) out[k:length(out)] <- right[j:length(right)]
  out
}

#' Merge sort (top-down).
#'
#' Split in half, sort each half recursively, merge. Stable. O(n log n) time
#' in every case, O(n) extra space; recursion depth is only log2(n), so even
#' a million elements stay far below R's nesting limit.
#'
#' @param xs Numeric vector.
#' @return A new sorted numeric vector.
#' @examples
#' merge_sort(c(5, -1, 3, 3))  # -1 3 3 5
merge_sort <- function(xs) {
  a <- as_numeric_vector(xs, "sort input")
  if (length(a) <= 1L) return(a)
  mid <- length(a) %/% 2L
  merge_sorted(merge_sort(a[1:mid]), merge_sort(a[(mid + 1L):length(a)]))
}

#' Merge sort of positions by key (helper of `merge_sort_by_key()`).
#'
#' Sorts the positions `pos` so that `keys[pos]` is ascending, splitting off
#' the first `length %/% 2` positions as the left half and taking from the
#' LEFT half on ties, so equal keys keep their input order.
#'
#' @param keys Numeric vector of all keys (read only, so never copied).
#' @param pos Integer vector of the positions to sort.
#' @return `pos`, reordered.
#' @keywords internal
core_merge_sort_positions <- function(keys, pos) {
  if (length(pos) <= 1L) return(pos)
  mid <- length(pos) %/% 2L
  left <- core_merge_sort_positions(keys, pos[1:mid])
  right <- core_merge_sort_positions(keys, pos[(mid + 1L):length(pos)])
  out <- integer(length(pos))
  i <- 1L; j <- 1L; k <- 1L
  while (i <= length(left) && j <= length(right)) {
    if (keys[left[i]] <= keys[right[j]]) {  # `<=`: the left one wins a tie
      out[k] <- left[i]; i <- i + 1L
    } else {
      out[k] <- right[j]; j <- j + 1L
    }
    k <- k + 1L
  }
  if (i <= length(left)) out[k:length(out)] <- left[i:length(left)]
  if (j <= length(right)) out[k:length(out)] <- right[j:length(right)]
  out
}

#' Merge sort of records by a numeric key (stable).
#'
#' Orders by `key(record)` only; records with equal keys keep their input
#' order. O(n log n) time, O(n) extra space.
#'
#' @param records List of records, e.g. `list(list(2, "a"), list(1, "b"))`.
#' @param key Function returning a record's numeric key (default: first field).
#' @return The records, reordered, as a new list.
#' @examples
#' merge_sort_by_key(list(list(2, "x"), list(1, "y"), list(2, "z")))  # (1,y) (2,x) (2,z)
merge_sort_by_key <- function(records, key = core_first_field) {
  keys <- core_sort_keys(records, key)
  as.list(records)[core_merge_sort_positions(keys, seq_along(keys))]
}
