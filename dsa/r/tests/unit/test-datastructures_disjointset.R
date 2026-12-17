# Unit tests: datastructures/disjointset (DisjointSet)
#
# Author: Animesh Kumar Dubey

test_that("n singletons to start with", {
  ds <- DisjointSet$new(4)
  expect_equal(ds$count(), 4)
  for (x in 0:3) {
    expect_equal(ds$find(x), x)
    expect_equal(ds$size_of(x), 1)
  }
  expect_equal(ds$groups(), list(0L, 1L, 2L, 3L))
  empty <- DisjointSet$new(0)
  expect_equal(empty$count(), 0)
  expect_equal(empty$groups(), list())
})

test_that("union merges sets and reports whether anything changed", {
  ds <- DisjointSet$new(6)
  expect_true(ds$union(0, 1))
  expect_true(ds$union(2, 3))
  expect_true(ds$union(1, 3))
  expect_false(ds$union(0, 2))           # already together
  expect_equal(ds$count(), 3)
  expect_true(ds$connected(0, 3))
  expect_false(ds$connected(0, 4))
  expect_equal(ds$size_of(2), 4)
  expect_equal(ds$groups(), list(0:3, 4L, 5L))
})

test_that("union by rank: a tie goes to the first argument's root", {
  ds <- DisjointSet$new(4)
  ds$union(1, 0)                         # tie: 1 becomes the root
  expect_equal(ds$find(0), 1)
  ds$union(2, 3)                         # tie: 2 becomes the root
  ds$union(3, 0)                         # roots 2 and 1, equal ranks: 2 (root of 3) wins
  expect_equal(ds$find(0), 2)
  expect_equal(ds$find(1), 2)
})

test_that("the lower-rank root goes under the higher-rank root", {
  ds <- DisjointSet$new(3)
  ds$union(0, 1)                         # root 0, rank 1
  ds$union(2, 0)                         # rank 0 vs rank 1: 2 goes under 0
  expect_equal(ds$find(2), 0)
})

test_that("bad elements are rejected", {
  ds <- DisjointSet$new(3)
  expect_error(ds$find(3), class = "tutorial_index_error")
  expect_error(ds$union(-1, 0), class = "tutorial_index_error")
  expect_error(ds$connected(0, 7), class = "tutorial_index_error")
  expect_error(ds$size_of(5), class = "tutorial_index_error")
  expect_error(DisjointSet$new(-2), class = "tutorial_value_error")
  expect_equal(ds$count(), 3)
})

test_that("path compression keeps long chains fast and correct", {
  n <- 5000
  ds <- DisjointSet$new(n)
  for (x in 1:(n - 1)) ds$union(x - 1, x)
  expect_equal(ds$count(), 1)
  expect_equal(ds$size_of(n - 1), n)
  expect_true(ds$connected(0, n - 1))
})
