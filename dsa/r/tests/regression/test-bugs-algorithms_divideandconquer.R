# Regression: named bugs in the divide-and-conquer lessons.
#
# Author: Animesh Kumar Dubey

test_that("merge_sort_count_inversions does not count equal pairs", {
  # Bug: `<` instead of `<=` in the merge takes from the right on ties.
  expect_identical(merge_sort_count_inversions(c(2, 2, 2, 2))$inversions, 0)
})

test_that("merge_sort_count_inversions adds every waiting left value, not 1", {
  expect_identical(merge_sort_count_inversions(c(5, 4, 3, 2, 1))$inversions, 10)
})

test_that("quickselect treats k as 1-based", {
  expect_identical(quickselect(c(30, 10, 20), 1), 10)
})

test_that("quickselect on 10,000 equal values finishes quickly (three-way partition)", {
  elapsed <- system.time(result <- quickselect(rep(4, 10000), 5000))[["elapsed"]]
  expect_identical(result, 4)
  expect_lt(elapsed, 10)
})

test_that("quickselect on 10,000 sorted values stays fast (middle pivot)", {
  elapsed <- system.time(result <- quickselect(as.numeric(1:10000), 9000))[["elapsed"]]
  expect_identical(result, 9000)
  expect_lt(elapsed, 10)
})

test_that("closest_pair checks pairs that straddle the split", {
  pts <- list(c(0, 0), c(1, 100), c(2, 0), c(3, 100), c(4, 0), c(5, 50), c(5, 51))
  expect_identical(closest_pair(pts), 1)
})

test_that("closest_pair returns the exact squared distance, not a rounded root", {
  expect_identical(closest_pair(list(c(0, 0), c(1, 1), c(5, 5))), 2)
})

test_that("strassen strips the zero padding", {
  a <- matrix(1:9, 3, 3)
  expect_identical(dim(strassen(a, a)), c(3L, 3L))
})

test_that("strassen gets the sign of C22 = M1 - M2 + M3 + M6 right", {
  expect_identical(strassen(rbind(c(1, 2), c(3, 4)), rbind(c(5, 6), c(7, 8)))[2, 2], 50)
})
