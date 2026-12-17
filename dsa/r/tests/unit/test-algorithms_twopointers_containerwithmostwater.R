# Unit tests: algorithms/twopointers/containerwithmostwater (max_area)
#
# Author: Animesh Kumar Dubey

test_that("max_area moves the shorter side", {
  expect_equal(max_area(c(1, 8, 6, 2, 5, 4, 8, 3, 7)), 49)
  expect_equal(max_area(c(1, 1)), 1)
  expect_equal(max_area(c(2)), 0)
  expect_equal(max_area(numeric(0)), 0)
})

test_that("max_area matches brute force on random input", {
  set.seed(3)
  for (trial in 1:20) {
    h <- sample(0:20, sample(2:15, 1), replace = TRUE)
    brute <- 0
    for (i in seq_along(h)) for (j in seq_along(h)) if (i < j) brute <- max(brute, (j - i) * min(h[i], h[j]))
    expect_equal(max_area(h), brute)
  }
})
