# Unit tests: algorithms/sorting/mergesort (merge_sort)
# The shared sorting contract lives in test_sort_contract() in tests/helpers.R.

test_sort_contract(merge_sort, "merge_sort")

test_that("merge_sort handles non-integer values", {
  expect_equal(merge_sort(c(2.5, -0.5, 1.25)), c(-0.5, 1.25, 2.5))
})

test_that("merge_sorted takes from the left run on ties and keeps the rest", {
  expect_equal(merge_sorted(c(1, 3, 5), c(2, 3, 6, 7)), c(1, 2, 3, 3, 5, 6, 7))
  expect_equal(merge_sorted(numeric(0), c(1, 2)), c(1, 2))
  expect_equal(merge_sorted(c(4), numeric(0)), 4)
})
