# Unit tests: Strategy (pricing functions).
#
# Author: Animesh Kumar Dubey

test_that("regular pricing multiplies", {
  expect_equal(price_line_item(regular_pricing(), 1999, 3), 5997)
  expect_equal(price_line_item(regular_pricing(), 1999, 0), 0)
})

test_that("percentage pricing rounds half up in integer cents", {
  expect_equal(price_line_item(percentage_pricing(10), 1999, 3), 5397) # 5397.3
  expect_equal(price_line_item(percentage_pricing(50), 5, 1), 3)       # 2.5 -> 3
  expect_equal(price_line_item(percentage_pricing(100), 999, 2), 0)
})

test_that("bulk pricing applies from the threshold", {
  s <- bulk_pricing(threshold = 10, discount_cents = 100)
  expect_equal(s(1000, 9), 9000)
  expect_equal(s(1000, 10), 9000)
  expect_equal(s(1000, 11), 9900)
  expect_equal(bulk_pricing(1, 500)(300, 2), 0) # never negative
})

test_that("strategies are swappable at run time", {
  strategies <- list(regular_pricing(), percentage_pricing(20), bulk_pricing(2, 100))
  totals <- vapply(strategies, function(s) price_line_item(s, 1000, 2), numeric(1))
  expect_equal(totals, c(2000, 1600, 1800))
})

test_that("make_pricing_strategy builds by name", {
  expect_equal(make_pricing_strategy("percentage", list(percent = 15))(333, 1), 283)
  expect_error(make_pricing_strategy("coupon"), class = "unknown_strategy_error")
})

test_that("invalid parameters and inputs are rejected", {
  expect_error(percentage_pricing(101), class = "invalid_price_error")
  expect_error(percentage_pricing(-1), class = "invalid_price_error")
  expect_error(bulk_pricing(0, 10), "threshold")
  expect_error(regular_pricing()(10, -1), "quantity")
  expect_error(regular_pricing()(1.5, 1), "unit_price_cents")
  expect_error(price_line_item("regular", 1, 1), "function")
})

test_that("a total too large to be exact is an error, not a price that is a cent off", {
  for (strategy in list(regular_pricing(), percentage_pricing(10), bulk_pricing(1, 1))) {
    expect_error(strategy(2^53 - 1, 3), class = "invalid_price_error")
    expect_error(strategy(2^60, 1), class = "invalid_price_error")
  }
  expect_equal(regular_pricing()(9e13, 1), 9e13)
})
