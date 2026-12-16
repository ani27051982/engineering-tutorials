# Unit tests: algorithms/sorting/insertionsort (insertion_sort)
# The shared sorting contract lives in test_sort_contract() in tests/helpers.R.

test_sort_contract(insertion_sort, "insertion_sort")

test_that("insertion_sort handles non-integer values", {
  expect_equal(insertion_sort(c(2.5, -0.5, 1.25)), c(-0.5, 1.25, 2.5))
})
