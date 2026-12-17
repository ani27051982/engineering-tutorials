# Regression: dsa/fixtures/regression/algorithms/twopointers.json.
#
# Author: Animesh Kumar Dubey

fixture <- read_fixture("algorithms/twopointers.json")

test_that("twopointers fixture: pair_sum", {
  for (case in fixture$pair_sum) {
    expect_equal(normalize_value(pair_sum(case$array, case$target)), normalize_value(case$expected))
  }
})

test_that("twopointers fixture: remove_duplicates", {
  for (case in fixture$remove_duplicates) {
    expect_equal(remove_duplicates(case$array), normalize_value(case$expected))
  }
})

test_that("twopointers fixture: is_palindrome", {
  for (case in fixture$is_palindrome) {
    expect_identical(is_palindrome(case$text), case$expected, label = sprintf("'%s'", case$text))
  }
})

test_that("twopointers fixture: max_area", {
  for (case in fixture$max_area) {
    expect_equal(max_area(case$heights), case$expected)
  }
})
