# Regression: named bugs in the greedy lessons.
#
# Author: Animesh Kumar Dubey

test_that("activity_selection sorts by finish time, not start time", {
  # Bug: sorting by start picks the long [0, 6] first and only fits 1.
  expect_identical(activity_selection(list(c(0, 6), c(1, 2), c(3, 4), c(5, 7))), c(1, 2, 3))
})

test_that("activity_selection lets touching activities share an endpoint", {
  # Bug: strict `>` instead of `>=`.
  expect_identical(activity_selection(list(c(1, 2), c(2, 3), c(3, 4))), c(0, 1, 2))
})

test_that("activity_selection returns original indices, not sorted positions", {
  expect_identical(activity_selection(list(c(5, 9), c(1, 2), c(3, 4), c(0, 6), c(5, 7), c(8, 9))),
                   c(1, 2, 4, 5))
})

test_that("fractional_knapsack keeps the fraction (no integer division)", {
  expect_equal(fractional_knapsack(3, 10, 1), 3.3333333333333335, tolerance = 1e-12)
})

test_that("fractional_knapsack orders by ratio, not by value or weight", {
  expect_equal(fractional_knapsack(c(4, 1, 3, 2), c(8, 7, 9, 1), 5), 18)
})

test_that("huffman heap breaks frequency ties by creation number", {
  # Bug: ordering the heap by frequency alone lets the library decide ties.
  expect_identical(huffman_codes(c(a = 1, b = 1, c = 2)), c(a = "10", b = "11", c = "0"))
})

test_that("huffman gives a lone symbol a non-empty code", {
  expect_identical(huffman_codes(c(x = 7)), c(x = "0"))
})

test_that("job_sequencing uses the LATEST free slot", {
  # Bug: the earliest free slot puts "a" in slot 1 and loses job "b" (profit 100).
  jobs <- list(list("a", 2, 100), list("b", 1, 50))
  expect_identical(job_sequencing(jobs)$profit, 150)
})

test_that("job_sequencing maps deadline 1 to the first slot", {
  # Bug: a 0-based slot table where deadline 1 maps nowhere.
  expect_identical(job_sequencing(list(list("x", 1, 5)))$schedule, "x")
})
