# Integration: quickselect (divide and conquer) agrees with the sorting
# lessons: the k-th smallest value is element k of the sorted vector, and the
# inversion-counting merge sort sorts like the plain merge sort lesson.
#
# Author: Animesh Kumar Dubey

test_that("quickselect(xs, k) equals merge_sort(xs)[k] for every k", {
  set.seed(4242)
  for (trial in 1:40) {
    xs <- sample(-100:100, sample(1:60, 1), replace = TRUE)
    sorted <- merge_sort(xs)
    for (k in unique(c(1, length(xs), sample(seq_along(xs), min(5, length(xs)))))) {
      expect_identical(quickselect(xs, k), sorted[k])
    }
  }
})

test_that("merge_sort_count_inversions sorts like merge_sort and quick_sort", {
  set.seed(99)
  for (trial in 1:40) {
    xs <- sample(-20:20, sample(0:50, 1), replace = TRUE)
    result <- merge_sort_count_inversions(xs)
    expect_identical(result$sorted, merge_sort(xs))
    expect_identical(result$sorted, quick_sort(xs))
    # The number of adjacent swaps insertion sort needs is the inversion count.
    expect_identical(result$inversions, as.numeric(sum(outer(xs, xs, ">") & upper.tri(diag(length(xs))))))
  }
})
