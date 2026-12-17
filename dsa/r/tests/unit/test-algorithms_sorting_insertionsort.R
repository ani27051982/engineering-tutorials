# Unit tests: algorithms/sorting/insertionsort (insertion_sort)
# The shared sorting contract lives in test_sort_contract() in tests/helpers.R.
#
# Author: Animesh Kumar Dubey

test_sort_contract(insertion_sort, "insertion_sort")

test_that("insertion_sort handles non-integer values", {
  expect_equal(insertion_sort(c(2.5, -0.5, 1.25)), c(-0.5, 1.25, 2.5))
})

test_that("insertion_sort_by_key is stable and compares keys only", {
  records <- list(list(3, "z"), list(1, "y"), list(3, "a"))
  expect_identical(insertion_sort_by_key(records), list(list(1, "y"), list(3, "z"), list(3, "a")))
  expect_identical(insertion_sort_by_key(list()), list())
  expect_error(insertion_sort_by_key(list(list(NA, "a"))), class = "tutorial_value_error")
})
