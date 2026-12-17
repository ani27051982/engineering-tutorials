# Integration: sorted input from a sorting lesson, searched with every
# sorted-search lesson; jump, interpolation and exponential search must agree
# with binary_search (leftmost index or -1), and lower_bound with the count of
# smaller values.
#
# Author: Animesh Kumar Dubey

test_that("every sorted search agrees with binary_search on seeded random data", {
  set.seed(314)
  for (trial in 1:40) {
    xs <- tim_sort(sample(-30:30, sample(0:80, 1), replace = TRUE))
    for (target in -32:32) {
      expected <- binary_search(xs, target)
      expect_equal(jump_search(xs, target), expected)
      expect_equal(interpolation_search(xs, target), expected)
      expect_equal(exponential_search(xs, target), expected)
      expect_equal(lower_bound(xs, target), sum(xs < target))
    }
  }
})

test_that("sorted searches agree on skewed and duplicate-heavy data", {
  xs <- radix_sort(c(2^(0:25), rep(7, 30), -(1:10)))
  for (target in c(xs, 3, 6, 8, 1e9, -100)) {
    expected <- binary_search(xs, target)
    expect_equal(jump_search(xs, target), expected)
    expect_equal(interpolation_search(xs, target), expected)
    expect_equal(exponential_search(xs, target), expected)
  }
})

test_that("ternary_search finds the same peak as a linear scan of a sorted rise and fall", {
  set.seed(5)
  for (trial in 1:20) {
    values <- sample(1:500, sample(1:40, 1))
    rise <- shell_sort(values[values %% 2 == 0])
    fall <- rev(bucket_sort(values[values %% 2 == 1]))
    xs <- c(rise, 1000, fall)
    expect_equal(ternary_search(xs), linear_search(xs, max(xs)))
  }
})
