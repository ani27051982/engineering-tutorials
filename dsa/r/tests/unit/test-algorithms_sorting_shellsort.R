# Unit tests: algorithms/sorting/shellsort (shell_sort)
# The shared sorting contract lives in test_sort_contract() in tests/helpers.R.
#
# Author: Animesh Kumar Dubey

test_sort_contract(shell_sort, "shell_sort")

test_that("shell_sort handles lengths that are not powers of two", {
  for (n in c(2, 3, 7, 33, 100)) {
    xs <- rev(seq_len(n))
    expect_equal(shell_sort(xs), as.numeric(seq_len(n)))
  }
})

test_that("shell_sort keeps duplicates", {
  expect_equal(shell_sort(c(3, 1, 3, 1, 2, 2)), c(1, 1, 2, 2, 3, 3))
})
