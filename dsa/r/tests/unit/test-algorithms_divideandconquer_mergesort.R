# Unit tests: algorithms/divideandconquer/mergesort (merge_sort_count_inversions)
#
# Author: Animesh Kumar Dubey

test_that("merge_sort_count_inversions sorts and counts", {
  expect_identical(merge_sort_count_inversions(c(2, 4, 1, 3, 5)),
                   list(sorted = c(1, 2, 3, 4, 5), inversions = 3))
  expect_identical(merge_sort_count_inversions(5:1)$inversions, 10)
  expect_identical(merge_sort_count_inversions(c(3, 1, 2, 3, 1))$inversions, 5)
})

test_that("equal values are not inversions", {
  expect_identical(merge_sort_count_inversions(c(2, 2, 2, 2))$inversions, 0)
})

test_that("merge_sort_count_inversions handles empty and single input", {
  expect_identical(merge_sort_count_inversions(numeric(0)), list(sorted = numeric(0), inversions = 0))
  expect_identical(merge_sort_count_inversions(list(7L)), list(sorted = 7, inversions = 0))
})

test_that("merge_sort_count_inversions agrees with counting every pair", {
  set.seed(8)
  for (trial in 1:25) {
    xs <- sample(-10:10, sample(0:30, 1), replace = TRUE)
    pairs <- if (length(xs) < 2) 0 else sum(outer(xs, xs, ">")[upper.tri(diag(length(xs)))])
    result <- merge_sort_count_inversions(xs)
    expect_identical(result$inversions, as.numeric(pairs))
    expect_identical(result$sorted, as.numeric(sort(xs)))
  }
})

test_that("merge_sort_count_inversions leaves its input alone and rejects NA", {
  xs <- c(3, 1, 2)
  merge_sort_count_inversions(xs)
  expect_identical(xs, c(3, 1, 2))
  expect_error(merge_sort_count_inversions(c(1, NA)), class = "tutorial_value_error")
})
