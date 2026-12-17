# algorithms/dynamicprogramming/knapsack/knapsack.R
#
# 0/1 knapsack, bottom-up dynamic programming on a 1-D table.
#
# R note on numbers: R integers are 32-bit (max about 2.1e9), so results are
# doubles. Doubles represent every whole number up to 2^53 exactly.
#
# Author: Animesh Kumar Dubey

#' 0/1 knapsack: best total value within a weight capacity.
#'
#' dp[c] = best value with capacity c using the items seen so far. Capacity
#' is walked DOWNWARDS for each item so dp[c - w] still means "without this
#' item"; walking upwards would let one item be taken twice (that is the
#' unbounded knapsack). O(n * capacity) time, O(capacity) space.
#'
#' @param weights Positive whole item weights.
#' @param values Item values (same length as `weights`).
#' @param capacity Non-negative whole capacity.
#' @return Maximum total value.
#' @examples
#' knapsack(c(1, 3, 4, 5), c(1, 4, 5, 7), 7)  # 9
knapsack <- function(weights, values, capacity) {
  weights <- unlist(weights)
  values <- unlist(values)
  capacity <- as_whole_count(capacity, "capacity")
  if (length(weights) != length(values)) raise_value_error("weights and values must have the same length")
  dp <- numeric(capacity + 1)  # dp[c + 1] answers capacity c
  for (k in seq_along(weights)) {
    w <- weights[k]
    if (w > capacity) next
    for (c in seq(capacity, w, by = -1)) {
      dp[c + 1] <- max(dp[c + 1], dp[c - w + 1] + values[k])
    }
  }
  dp[capacity + 1]
}
