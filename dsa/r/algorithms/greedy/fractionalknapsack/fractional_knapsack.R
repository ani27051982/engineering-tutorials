# algorithms/greedy/fractionalknapsack/fractional_knapsack.R
#
# Fractional knapsack: items may be split, so the greedy "best value per unit
# of weight first" is optimal (unlike the 0/1 knapsack in
# ../../dynamicprogramming/knapsack, where greedy fails).
#
# Author: Animesh Kumar Dubey

#' Item positions sorted by value/weight ratio, best first (private helper).
#'
#' Ratios are compared by cross-multiplication, `v[i] * w[j]` vs
#' `v[j] * w[i]`, which is exact for whole numbers, instead of by the
#' rounded doubles `v / w`. Base R's `order()` takes keys, not a comparison
#' function, so this is a small bottom-up merge sort on positions. On equal
#' ratios the lower position comes first (merge sort is stable).
#' O(n log n) time, O(n) space.
#'
#' @param weights,values Numeric vectors of the same length.
#' @return Integer vector of 1-based positions.
#' @keywords internal
more_order_by_ratio_desc <- function(weights, values) {
  # TRUE when item i should come before item j (strictly better ratio).
  better <- function(i, j) values[i] * weights[j] > values[j] * weights[i]
  idx <- seq_along(weights)
  n <- length(idx)
  width <- 1L
  while (width < n) {
    merged <- integer(n)
    for (lo in seq(1L, n, by = 2L * width)) {
      mid <- min(lo + width - 1L, n)
      hi <- min(lo + 2L * width - 1L, n)
      i <- lo; j <- mid + 1L; k <- lo
      while (i <= mid || j <= hi) {
        # Take from the right run only when it is strictly better: stability.
        if (j <= hi && (i > mid || better(idx[j], idx[i]))) {
          merged[k] <- idx[j]; j <- j + 1L
        } else {
          merged[k] <- idx[i]; i <- i + 1L
        }
        k <- k + 1L
      }
    }
    idx <- merged
    width <- 2L * width
  }
  idx
}

#' Best total value when any fraction of an item may be taken.
#'
#' Greedy: take items in order of value per unit weight, best first; take
#' `min(weight, room left)` of each, worth `value * taken / weight`, until
#' the knapsack is full. Exchange argument: swapping any amount of a
#' lower-ratio item for the same weight of a higher-ratio one never lowers
#' the total, so the greedy fill is optimal.
#' O(n log n) time (the sort), O(n) space.
#'
#' @param weights Numeric vector of positive weights.
#' @param values Numeric vector of non-negative values, same length.
#' @param capacity Non-negative capacity.
#' @return The best total value, a double (may be fractional).
#'   `tutorial_value_error` on a length mismatch, negative capacity, a
#'   weight `<= 0` or a negative value.
#' @examples
#' fractional_knapsack(c(10, 20, 30), c(60, 100, 120), 50)  # 240
fractional_knapsack <- function(weights, values, capacity) {
  w <- as_numeric_vector(weights, "weights")
  v <- as_numeric_vector(values, "values")
  if (length(w) != length(v)) raise_value_error("weights and values must have the same length")
  if (!is.numeric(capacity) || length(capacity) != 1L || is.na(capacity) || capacity < 0) {
    raise_value_error("capacity must be a single non-negative number")
  }
  if (any(w <= 0)) raise_value_error("every weight must be > 0")
  if (any(v < 0)) raise_value_error("every value must be >= 0")
  total <- 0
  room <- as.numeric(capacity)
  for (i in more_order_by_ratio_desc(w, v)) {
    if (room == 0) break
    take <- min(w[i], room)
    total <- total + v[i] * take / w[i]   # real division: a third of an item is a third
    room <- room - take
  }
  total
}
