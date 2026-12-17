# algorithms/dynamicprogramming/coinchange/coin_change.R
#
# Coin change (fewest coins), bottom-up dynamic programming.
#
# R note on numbers: R integers are 32-bit (max about 2.1e9), so results are
# doubles. Doubles represent every whole number up to 2^53 exactly.
#
# Author: Animesh Kumar Dubey

#' Fewest coins that add up to `amount` (unlimited coins of each value).
#'
#' dp[x] = fewest coins for amount x = 1 + min over coins c <= x of dp[x - c].
#' Greedy (always the largest coin) fails for coins like 1, 3, 4 and amount
#' 6 (greedy 4+1+1, optimum 3+3), which is why DP is needed.
#' O(amount * length(coins)) time, O(amount) space.
#'
#' @param coins Vector of positive whole coin values.
#' @param amount Non-negative whole target.
#' @return Minimum number of coins, or -1 if the amount cannot be made.
#' @examples
#' coin_change(c(1, 2, 5), 11)  # 3
coin_change <- function(coins, amount) {
  coins <- unlist(coins)
  amount <- as_whole_count(amount, "amount")
  if (length(coins) > 0 && (!is.numeric(coins) || any(coins <= 0) || any(coins != floor(coins)))) {
    raise_value_error("coins must be positive whole numbers")
  }
  unreachable <- amount + 1  # more coins than any real answer can need
  dp <- c(0, rep(unreachable, amount))  # dp[x + 1] answers amount x
  for (x in seq_len(amount)) {
    for (c in coins) {
      if (c <= x) dp[x + 1] <- min(dp[x + 1], dp[x - c + 1] + 1)
    }
  }
  if (dp[amount + 1] > amount) -1 else dp[amount + 1]
}
