# Unit tests: algorithms/sorting/bubblesort (bubble_sort, bubble_sort_by_key)
# The shared sorting contract lives in test_sort_contract() in tests/helpers.R.
#
# Author: Animesh Kumar Dubey

test_sort_contract(bubble_sort, "bubble_sort")

test_that("bubble_sort stops after one pass on sorted input", {
  passes <- 0
  expect_equal(bubble_sort(1:50, on_pass = function() passes <<- passes + 1), as.numeric(1:50))
  expect_equal(passes, 1)
})

test_that("bubble_sort needs n - 1 passes on reversed input", {
  passes <- 0
  bubble_sort(5:1, on_pass = function() passes <<- passes + 1)
  expect_equal(passes, 4)
})

test_that("bubble_sort_by_key is stable and compares keys only", {
  records <- list(list(2, "z"), list(1, "y"), list(2, "a"), list(1, "b"))
  expect_identical(bubble_sort_by_key(records), list(list(1, "y"), list(1, "b"), list(2, "z"), list(2, "a")))
  expect_identical(bubble_sort_by_key(list()), list())
  by_length <- bubble_sort_by_key(list("ccc", "a", "bb"), key = nchar)
  expect_identical(by_length, list("a", "bb", "ccc"))
})

test_that("bubble_sort_by_key rejects a key that is not a single number", {
  expect_error(bubble_sort_by_key(list(list("x", 1))), class = "tutorial_value_error")
  expect_error(bubble_sort_by_key(c(1, 2)), class = "tutorial_value_error")
})
