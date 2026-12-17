# algorithms/searching/binarysearchonanswer/ship_within_days.R
#
# Binary search on the answer, worked example 2: the smallest ship capacity
# that delivers all packages, in order, within a number of days.
#
# Author: Animesh Kumar Dubey

#' Days needed to ship `weights` in order with a given capacity (greedy).
#'
#' Load packages onto the current day while they fit; start a new day when
#' the next package would exceed the capacity. Greedy is optimal here: filling
#' each day as much as possible never delays a later package. O(n).
#'
#' @param weights Numeric vector of positive package weights (in order).
#' @param capacity Capacity, at least `max(weights)`.
#' @return Number of days used.
#' @keywords internal
core_ship_days_needed <- function(weights, capacity) {
  days <- 1
  load <- 0
  for (w in weights) {
    if (load + w > capacity) {
      days <- days + 1
      load <- 0
    }
    load <- load + w
  }
  days
}

#' Minimum ship capacity to ship all packages, in order, within `days` days.
#'
#' Each day ships a contiguous run of packages whose total is <= capacity.
#' Feasibility is monotone in the capacity (a bigger ship never needs more
#' days), so binary-search the FIRST feasible capacity in
#' `[max(weights), sum(weights)]`: below the heaviest package nothing works,
#' and with the total weight one day is enough. O(n log(sum(weights))) time,
#' O(1) extra space.
#'
#' @param weights Numeric vector of positive whole-number weights.
#' @param days Whole number >= 1.
#' @return The minimum capacity; `tutorial_value_error` for empty weights, a
#'   weight <= 0 or days < 1.
#' @examples
#' ship_within_days(c(1, 2, 3, 4, 5, 6, 7, 8, 9, 10), 5)  # 15
ship_within_days <- function(weights, days) {
  w <- as_numeric_vector(weights, "weights")
  if (length(w) == 0L) raise_value_error("weights must not be empty")
  if (any(w <= 0) || any(w != floor(w))) raise_value_error("every weight must be a positive whole number")
  days <- as_whole_count(days, "days")
  if (days < 1) raise_value_error("days must be at least 1")
  lo <- max(w)
  hi <- sum(w)
  # Invariant: hi is feasible; every capacity below lo is not.
  while (lo < hi) {
    mid <- lo + (hi - lo) %/% 2
    if (core_ship_days_needed(w, mid) <= days) hi <- mid else lo <- mid + 1
  }
  lo
}
