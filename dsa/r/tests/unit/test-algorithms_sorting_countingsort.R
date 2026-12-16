# Unit tests: algorithms/sorting/countingsort (counting_sort)
# The shared sorting contract lives in test_sort_contract() in tests/helpers.R.

test_sort_contract(counting_sort, "counting_sort")

test_that("counting_sort rejects non-integer values", {
  expect_error(counting_sort(c(2.5, -0.5, 1.25)), class = "tutorial_value_error")
})
