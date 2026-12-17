# Regression: named tests for algorithms bugs that are easy to reintroduce.
# Each test name says which bug it guards against. A new lesson adds its own
# test-bugs-algorithms_<topic>.R file instead of editing this one.
#
# Author: Animesh Kumar Dubey

test_that("quick_sort on 10,000 sorted elements neither recurses deeply nor goes quadratic", {
  # Bug: first-element pivot on sorted input -> n-deep recursion
  # ("evaluation nested too deeply" in R) and O(n^2) time.
  xs <- as.numeric(1:10000)
  expect_equal(quick_sort(xs), xs)
  expect_equal(quick_sort(rev(xs)), xs)
})

test_that("quick_sort on 10,000 equal elements stays fast (three-way partition)", {
  # Bug: two-way partition puts every equal element on one side -> O(n^2).
  elapsed <- system.time(result <- quick_sort(rep(7, 10000)))[["elapsed"]]
  expect_equal(result, rep(7, 10000))
  expect_lt(elapsed, 10)
})

test_that("DFS on a 10,000-vertex path does not hit R's recursion limit", {
  # Bug: textbook recursive DFS nests one call per vertex on a path graph.
  n <- 10000
  path <- lapply(0:(n - 2), function(u) c(u, u + 1))
  expect_equal(dfs(n, path, directed = TRUE, source = 0), 0:(n - 1))
})

test_that("binary_search returns the leftmost of many duplicates", {
  # Bug: classic binary search returns whichever duplicate the midpoint hits.
  xs <- c(rep(1, 5), rep(2, 1000), 3)
  expect_equal(binary_search(xs, 2), 5)
})

test_that("fibonacci(70) is exact, not rounded", {
  # Bug (R-specific): R integers overflow at 2^31 - 1 and become NA; doubles are
  # exact only up to 2^53, which fib(70) is below.
  expect_identical(fibonacci(70), 190392490709135)
  expect_identical(sprintf("%.0f", fibonacci_memo(70)), "190392490709135")
})
