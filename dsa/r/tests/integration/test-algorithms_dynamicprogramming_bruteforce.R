# Integration 5: dynamic programming cross-checked against brute force on
# seeded random small inputs. Brute force is slow but obviously correct,
# which makes it the perfect oracle for small cases.
#
# Author: Animesh Kumar Dubey

#' Fewest coins by trying every multiset of coins up to `amount` coins (BFS over amounts).
brute_coin_change <- function(coins, amount) {
  if (amount == 0) return(0)
  reachable <- 0
  for (count in seq_len(amount)) {
    reachable <- unique(as.vector(outer(reachable, coins, `+`)))
    reachable <- reachable[reachable <= amount]
    if (amount %in% reachable) return(count)
    if (length(reachable) == 0) break
  }
  -1
}

#' Best knapsack value by enumerating all 2^n subsets.
brute_knapsack <- function(weights, values, capacity) {
  n <- length(weights)
  best <- 0
  for (mask in seq_len(2^n) - 1) {
    chosen <- bitwAnd(mask, 2^(seq_len(n) - 1)) > 0
    if (sum(weights[chosen]) <= capacity) best <- max(best, sum(values[chosen]))
  }
  best
}

test_that("coin_change matches brute force", {
  set.seed(314)
  for (trial in 1:40) {
    coins <- sort(unique(sample(1:12, sample(1:4, 1))))
    amount <- sample(0:30, 1)
    expect_equal(coin_change(coins, amount), brute_coin_change(coins, amount),
                 label = sprintf("coins=%s amount=%d", paste(coins, collapse = ","), amount))
  }
})

test_that("knapsack matches brute force", {
  set.seed(271)
  for (trial in 1:40) {
    n <- sample(0:8, 1)
    weights <- sample(1:10, n, replace = TRUE)
    values <- sample(1:20, n, replace = TRUE)
    capacity <- sample(0:25, 1)
    expect_equal(knapsack(weights, values, capacity), brute_knapsack(weights, values, capacity))
  }
})

test_that("memoized and bottom-up fibonacci agree for n in 0..78", {
  for (n in 0:78) expect_identical(fibonacci_memo(n), fibonacci_bottom_up(n))
})
