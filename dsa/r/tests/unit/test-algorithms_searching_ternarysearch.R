# Unit tests: algorithms/searching/ternarysearch (ternary_search)
#
# Author: Animesh Kumar Dubey

test_that("ternary_search finds the peak of a unimodal vector", {
  expect_equal(ternary_search(c(1, 3, 5, 7, 6, 2)), 3)
  expect_equal(ternary_search(c(1, 3, 2)), 1)
  expect_equal(ternary_search(c(-5, -3, -1, -2)), 2)
})

test_that("ternary_search handles monotone vectors and tiny inputs", {
  expect_equal(ternary_search(1:10), 9)
  expect_equal(ternary_search(10:1), 0)
  expect_equal(ternary_search(9), 0)
  expect_equal(ternary_search(c(1, 2)), 1)
  expect_equal(ternary_search(c(2, 1)), 0)
})

test_that("ternary_search agrees with which.max on random unimodal vectors", {
  set.seed(13)
  for (trial in 1:50) {
    up <- sort(sample(1:1000, sample(0:30, 1)))
    down <- sort(sample(1:999, sample(0:30, 1)), decreasing = TRUE)
    xs <- c(up, 1000, down)  # strictly up, peak, strictly down
    expect_equal(ternary_search(xs), which.max(xs) - 1)
  }
})

test_that("ternary_search on a plateau is deterministic but may miss the peak", {
  expect_equal(ternary_search(c(0, 0, 0, 0, 0, 0, 0, 9, 0)), 0)  # documented limitation
})

test_that("ternary_search rejects empty input", {
  expect_error(ternary_search(numeric(0)), class = "tutorial_empty_error")
})
