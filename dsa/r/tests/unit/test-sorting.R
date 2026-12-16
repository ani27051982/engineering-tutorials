# Unit tests: algorithms/sorting

sorters <- list(
  insertion_sort = insertion_sort,
  merge_sort = merge_sort,
  quick_sort = quick_sort,
  heap_sort = heap_sort,
  counting_sort = counting_sort
)

for (name in names(sorters)) {
  sort_fn <- sorters[[name]]

  test_that(paste(name, "handles empty and single-element input"), {
    expect_equal(sort_fn(numeric(0)), numeric(0))
    expect_equal(sort_fn(c(7)), 7)
  })

  test_that(paste(name, "sorts duplicates and negatives"), {
    expect_equal(sort_fn(c(3, -1, 3, 0, -1)), c(-1, -1, 0, 3, 3))
    expect_equal(sort_fn(c(5, 4, 3, 2, 1)), 1:5)
  })

  test_that(paste(name, "agrees with base::sort on seeded random input"), {
    set.seed(42)
    for (trial in 1:20) {
      xs <- sample(-50:50, sample(0:40, 1), replace = TRUE)
      expect_equal(sort_fn(xs), as.numeric(sort(xs)))
    }
  })

  test_that(paste(name, "never modifies its input"), {
    xs <- c(3, 1, 2)
    sort_fn(xs)
    expect_equal(xs, c(3, 1, 2))
  })

  test_that(paste(name, "accepts a list of numbers and rejects NA"), {
    expect_equal(sort_fn(list(2L, 1L)), c(1, 2))
    expect_error(sort_fn(c(1, NA)), class = "tutorial_value_error")
    expect_error(sort_fn(c("b", "a")), class = "tutorial_value_error")
  })
}

test_that("comparison sorts handle non-integer values", {
  xs <- c(2.5, -0.5, 1.25)
  for (name in c("insertion_sort", "merge_sort", "quick_sort", "heap_sort")) {
    expect_equal(sorters[[name]](xs), c(-0.5, 1.25, 2.5), label = name)
  }
  expect_error(counting_sort(xs), class = "tutorial_value_error")
})
