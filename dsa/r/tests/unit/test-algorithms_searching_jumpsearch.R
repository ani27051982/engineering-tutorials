# Unit tests: algorithms/searching/jumpsearch (jump_search)
#
# Author: Animesh Kumar Dubey

test_that("jump_search finds the leftmost index or -1", {
  xs <- c(0, 1, 1, 2, 3, 5, 8, 13, 21)
  expect_equal(jump_search(xs, 1), 1)
  expect_equal(jump_search(xs, 21), 8)
  expect_equal(jump_search(xs, 0), 0)
  expect_equal(jump_search(xs, 4), -1)
  expect_equal(jump_search(xs, -3), -1)
  expect_equal(jump_search(xs, 99), -1)
})

test_that("jump_search handles empty and one-element input", {
  expect_equal(jump_search(numeric(0), 1), -1)
  expect_equal(jump_search(7, 7), 0)
  expect_equal(jump_search(7, 8), -1)
})

test_that("jump_search returns the leftmost copy when duplicates span blocks", {
  xs <- c(1, 2, rep(3, 10), 4, 5, 6, 7)  # n = 16, step 4
  expect_equal(jump_search(xs, 3), 2)
})

test_that("jump_search agrees with binary_search on seeded random data", {
  set.seed(21)
  for (trial in 1:30) {
    xs <- sort(sample(-20:20, sample(0:40, 1), replace = TRUE))
    for (target in -21:21) expect_equal(jump_search(xs, target), binary_search(xs, target))
  }
})

test_that("jump_search rejects a bad target or input", {
  expect_error(jump_search(c(1, 2), NA), class = "tutorial_value_error")
  expect_error(jump_search(c(1, NA), 1), class = "tutorial_value_error")
})
