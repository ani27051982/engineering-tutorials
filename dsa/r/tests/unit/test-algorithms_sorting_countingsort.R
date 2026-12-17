# Unit tests: algorithms/sorting/countingsort (counting_sort)
# The shared sorting contract lives in test_sort_contract() in tests/helpers.R.
#
# Author: Animesh Kumar Dubey

test_sort_contract(counting_sort, "counting_sort")

test_that("counting_sort rejects non-integer values", {
  expect_error(counting_sort(c(2.5, -0.5, 1.25)), class = "tutorial_value_error")
})

test_that("counting_sort_by_key is stable (right-to-left placement)", {
  records <- list(list(2, "d"), list(-1, "c"), list(2, "b"), list(-1, "a"))
  expect_identical(counting_sort_by_key(records), list(list(-1, "c"), list(-1, "a"), list(2, "d"), list(2, "b")))
  expect_identical(counting_sort_by_key(list()), list())
  expect_error(counting_sort_by_key(list(list(1.5, "a"))), class = "tutorial_value_error")
})
