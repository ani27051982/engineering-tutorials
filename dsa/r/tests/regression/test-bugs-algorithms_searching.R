# Regression: named tests for searching bugs that are easy to reintroduce.
# Each test name says which bug it guards against.
#
# Author: Animesh Kumar Dubey

searching_fixture <- read_fixture("algorithms/searching.json")
core_search_bug_case <- function(key, name) Filter(function(case) identical(case$name, name), searching_fixture[[key]])[[1]]

test_that("interpolation_search_all_equal_divides_by_zero", {
  for (name in c("all equal hit", "all equal miss above", "all equal miss below")) {
    case <- core_search_bug_case("sorted_search", name)
    expect_equal(interpolation_search(case$array, case$target), case$expected, label = name)
  }
})

test_that("interpolation_search_precedence_of_integer_division", {
  # Bug (R-specific): `(t - a[lo]) * (hi - lo) %/% d` computes (hi - lo) %/% d first,
  # probing lo every time (O(n) on uniform data, wrong index arithmetic).
  xs <- seq(0, 990, by = 10)
  expect_equal(interpolation_search(xs, 500), 50)
})

test_that("jump_search_returns_non_leftmost_duplicate", {
  for (name in c("long block of duplicates", "duplicates straddle a jump block")) {
    case <- core_search_bug_case("sorted_search", name)
    expect_equal(jump_search(case$array, case$target), case$expected, label = name)
  }
})

test_that("exponential_search_skips_index_zero_or_last", {
  for (name in c("multiples of three first", "multiples of three last", "target at index 16 of 17")) {
    case <- core_search_bug_case("sorted_search", name)
    expect_equal(exponential_search(case$array, case$target), case$expected, label = name)
  }
})

test_that("integer_sqrt_mid_squared_overflows", {
  expect_equal(integer_sqrt(9007199254740991), 94906265)
  expect_equal(integer_sqrt(2147483647), 46340)
})

test_that("binary_search_mid_overflow", {
  # In fixed-width languages (lo + hi) / 2 overflows; `lo + (hi - lo) %/% 2` cannot.
  # R doubles do not overflow, but the safe midpoint must still pick the right element
  # in a long array of distinct values.
  xs <- as.numeric(0:199999)
  expect_equal(binary_search(xs, 199999), 199999)
  expect_equal(lower_bound(xs, 1e9), 200000)
})

test_that("ship_capacity_lower_bound_below_heaviest_package", {
  for (name in c("single package", "one per day")) {
    case <- core_search_bug_case("ship_within_days", name)
    expect_equal(ship_within_days(case$weights, case$days), case$expected, label = name)
  }
})

test_that("koko_hours_float_ceil", {
  case <- core_search_bug_case("min_eating_speed", "huge pile")
  expect_equal(min_eating_speed(case$piles, case$h), case$expected)
  expect_equal(min_eating_speed(c(1e15, 1), 2), 1e15)  # (p + k - 1) %/% k stays exact
})
