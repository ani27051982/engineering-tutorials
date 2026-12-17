# algorithms/sorting/radixsort/radix_sort.R
#
# LSD radix sort, base 10: sort by the last digit, then by the tens digit,
# and so on, each pass a STABLE distribution by one digit.
#
# Contract shared by every sort in algorithms/sorting (see ../README.md):
#   * input: a numeric vector (or a list of numbers) without NA
#   * output: a NEW numeric vector in ascending order
#   * the input is never modified (R arguments are copy-on-modify, so writing
#     into the local copy can never reach the caller's vector)
#
# Negative numbers: every key is shifted by the minimum (key - min >= 0) and
# the digits are taken from the SHIFTED key. We move whole elements (their
# positions), never rebuild numbers from digits, so nothing has to be
# un-shifted afterwards. R doubles hold the shifted keys exactly (up to
# 2^53), so keys in [-10^9, 10^9] (a shifted range of 2 * 10^9, more than a
# 32-bit integer holds) are no problem.
#
# Author: Animesh Kumar Dubey

#' Radix-sort whole-number keys, returning the stable order of positions.
#'
#' One pass per decimal digit of `max - min` (at least one pass). Each pass is
#' a counting sort on that digit that places elements walking RIGHT TO LEFT
#' into the end of their digit's slot range, so equal digits keep their
#' current order. Stability of every pass is exactly why LSD radix sort works:
#' after the pass on digit d, the order is by the last d digits, and ties on
#' the new digit keep the order from the earlier digits.
#'
#' @param keys Numeric vector of whole numbers.
#' @return Integer vector `pos` such that `keys[pos]` is sorted, stably.
#' @keywords internal
core_radix_sort_order <- function(keys) {
  n <- length(keys)
  pos <- seq_len(n)
  if (n == 0L) return(pos)
  low <- min(keys)
  span <- max(keys) - low
  place <- 1
  repeat {
    # Digit (0..9) of each element's shifted key, in the current order.
    digit <- ((keys[pos] - low) %/% place) %% 10
    counts <- tabulate(digit + 1L, nbins = 10L)
    slot_end <- cumsum(counts)  # last slot (1-based) of each digit's range
    out <- integer(n)
    for (i in n:1) {            # right to left keeps equal digits in order
      d <- digit[i] + 1L
      out[slot_end[d]] <- pos[i]
      slot_end[d] <- slot_end[d] - 1L
    }
    pos <- out
    place <- place * 10
    if (place > span) break     # every digit of the largest shifted key is used
  }
  pos
}

#' LSD radix sort (base 10) for whole numbers, negatives included.
#'
#' O(d * (n + 10)) time where d is the number of decimal digits of
#' `max - min`, O(n) extra space. Stable. Beats comparison sorts when d is
#' small compared with log2(n); needs whole-number keys (`tutorial_value_error`
#' otherwise).
#'
#' @param xs Numeric vector of whole numbers.
#' @return A new sorted numeric vector.
#' @examples
#' radix_sort(c(170, 45, 75, -90, 802, 24, 2, 66))  # -90 2 24 45 66 75 170 802
radix_sort <- function(xs) {
  a <- as_numeric_vector(xs, "sort input")
  if (any(a != floor(a))) raise_value_error("radix_sort needs whole numbers")
  a[core_radix_sort_order(a)]
}

#' Radix sort of records by a whole-number key (stable).
#'
#' @param records List of records.
#' @param key Function returning a record's whole-number key (default: first field).
#' @return The records, reordered, as a new list.
#' @examples
#' radix_sort_by_key(list(list(10, "a"), list(-5, "b"), list(10, "c")))  # (-5,b) (10,a) (10,c)
radix_sort_by_key <- function(records, key = core_first_field) {
  keys <- core_sort_keys(records, key, whole = TRUE)
  as.list(records)[core_radix_sort_order(keys)]
}
