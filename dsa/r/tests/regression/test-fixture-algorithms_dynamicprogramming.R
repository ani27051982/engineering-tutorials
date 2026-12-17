# Regression: dsa/fixtures/regression/algorithms/dynamicprogramming.json.
#
# Author: Animesh Kumar Dubey

fixture <- read_fixture("algorithms/dynamicprogramming.json")

test_that("dynamicprogramming fixture: fibonacci (memoized and bottom-up)", {
  for (case in fixture$fibonacci) {
    # identical(): fib(70) must be exact, not merely within a tolerance.
    expect_identical(fibonacci_memo(case$n), as.numeric(case$expected), label = paste("memo", case$n))
    expect_identical(fibonacci_bottom_up(case$n), as.numeric(case$expected), label = paste("bottom-up", case$n))
  }
})

test_that("dynamicprogramming fixture: coin_change", {
  for (case in fixture$coin_change) {
    expect_equal(coin_change(case$coins, case$amount), case$expected,
                 label = sprintf("coins=%s amount=%d", paste(unlist(case$coins), collapse = ","), case$amount))
  }
})

test_that("dynamicprogramming fixture: lcs", {
  for (case in fixture$lcs) {
    expect_equal(lcs(case$a, case$b), case$expected, label = sprintf("lcs('%s', '%s')", case$a, case$b))
  }
})

test_that("dynamicprogramming fixture: knapsack", {
  for (case in fixture$knapsack) {
    expect_equal(knapsack(case$weights, case$values, case$capacity), case$expected)
  }
})
