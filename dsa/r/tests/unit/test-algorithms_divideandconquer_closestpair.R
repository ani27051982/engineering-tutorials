# Unit tests: algorithms/divideandconquer/closestpair (closest_pair)
#
# Author: Animesh Kumar Dubey

test_that("closest_pair returns the squared distance", {
  expect_identical(closest_pair(list(c(0, 0), c(3, 4))), 25)
  expect_identical(closest_pair(list(c(2, 3), c(12, 30), c(40, 50), c(5, 1), c(12, 10), c(3, 4))), 2)
})

test_that("closest_pair finds pairs that straddle the split and duplicates", {
  pts <- list(c(0, 0), c(1, 100), c(2, 0), c(3, 100), c(4, 0), c(5, 50), c(5, 51))
  expect_identical(closest_pair(pts), 1)
  expect_identical(closest_pair(list(c(1, 1), c(5, 5), c(1, 1))), 0)
})

test_that("closest_pair accepts a matrix and agrees with brute force", {
  set.seed(99)
  for (trial in 1:20) {
    n <- sample(2:40, 1)
    m <- cbind(sample(-50:50, n, replace = TRUE), sample(-50:50, n, replace = TRUE))
    brute <- min(as.matrix(dist(m))[upper.tri(diag(n))]^2)
    expect_equal(closest_pair(m), brute)
  }
})

test_that("closest_pair needs at least two well-formed points", {
  expect_error(closest_pair(list()), class = "tutorial_value_error")
  expect_error(closest_pair(list(c(1, 2))), class = "tutorial_value_error")
  expect_error(closest_pair(list(c(1, 2), c(1, 2, 3))), class = "tutorial_value_error")
  expect_error(closest_pair(matrix(1, 3, 3)), class = "tutorial_value_error")
})
