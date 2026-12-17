# Regression: named bugs in the disjoint set (contract section 10).
#
# Author: Animesh Kumar Dubey

test_that("union_by_rank_tie_makes_first_root_parent", {
  ds <- DisjointSet$new(2)
  ds$union(1, 0)
  expect_equal(ds$find(0), 1)
  expect_equal(ds$find(1), 1)
})

test_that("union_by_rank_increments_rank_only_on_tie", {
  # Bug: incrementing the rank on every union makes later unions pick the
  # wrong root. 0 absorbs 1 (tie, rank 1), then 2 (no tie, rank stays 1);
  # merging with {3, 4} (rank 1) is then a tie won by the first argument.
  ds <- DisjointSet$new(5)
  ds$union(0, 1)
  ds$union(0, 2)
  ds$union(3, 4)
  ds$union(3, 0)                          # tie: 3's root wins
  expect_equal(ds$find(0), 3)
  expect_equal(ds$size_of(4), 5)
})

test_that("union_same_set_returns_false_and_keeps_count", {
  ds <- DisjointSet$new(3)
  ds$union(0, 1)
  expect_false(ds$union(1, 0))
  expect_false(ds$union(2, 2))
  expect_equal(ds$count(), 2)
  expect_equal(ds$size_of(0), 2)
})
