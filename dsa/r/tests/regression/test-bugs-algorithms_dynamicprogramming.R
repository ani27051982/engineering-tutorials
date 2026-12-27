# Regression: named bugs in the dynamic programming lessons added with
# longestincreasingsubsequence, editdistance and matrixchainmultiplication.
# (fibonacci, lcs, coin change and the older knapsack bugs live in test-bugs-algorithms.R.)
#
# Author: Animesh Kumar Dubey

test_that("LIS is strict: non-strict comparison or upper bound would count equal values", {
  # Bug: `<=` in the DP, or bisect_right / upper bound in patience sorting.
  expect_identical(lis_length(c(7, 7, 7, 7)), 1)
  expect_identical(lis_sequence(c(7, 7, 7, 7)), 7)
})

test_that("lis_sequence is not rebuilt from the patience piles", {
  # Bug: reconstructing from patience sorting gives 2 3 7 18, a valid LIS
  # but not the canonical one (earliest positions).
  expect_identical(lis_sequence(c(10, 9, 2, 5, 3, 7, 101, 18)), c(2, 5, 7, 101))
})

test_that("edit_distance initialises row and column 0 to 0..n", {
  # Bug: leaving the first row/column at 0 makes "" vs "abc" cost 0.
  expect_identical(edit_distance("", "abc"), 3)
  expect_identical(edit_distance("abc", ""), 3)
})

test_that("edit_distance charges 1 for a substitution and is case-sensitive", {
  # Bugs: substitution priced as delete + insert (2); comparing case-insensitively.
  expect_identical(edit_distance("a", "b"), 1)
  expect_identical(edit_distance("A", "a"), 1)
})

test_that("matrix_chain uses dims[k] as the shared dimension of split k", {
  # Bug: an off-by-one between matrix index and dims index gives a wrong cost.
  expect_identical(matrix_chain(c(40, 20, 30, 10, 30))$cost, 26000)
  expect_identical(matrix_chain(c(30, 35, 15, 5, 10, 20, 25))$cost, 15125)
})

test_that("matrix_chain keeps the FIRST minimising split on ties", {
  # Bug: `<=` while scanning k takes the last minimum: "((A1A2)A3)".
  expect_identical(matrix_chain(c(10, 10, 10, 10))$parenthesization, "(A1(A2A3))")
})

test_that("knapsack totals go past 32 bits", {
  # Bug: an integer table makes the total of two items worth 2e9 each NA (or
  # wraps it in other languages) and answers 2e9, the value of one item.
  expect_identical(knapsack(c(1L, 1L), c(2000000000L, 2000000000L), 2L), 4e9)
})

test_that("matrix_chain never picks a split whose cost overflowed", {
  # Bug: 64-bit integers wrap the 2^66 of A2A3 to 0, so the worst order looks cheapest.
  expect_identical(
    matrix_chain(c(1, 4194304, 4194304, 4194304)),
    list(cost = 35184372088832, parenthesization = "((A1A2)A3)")
  )
})
