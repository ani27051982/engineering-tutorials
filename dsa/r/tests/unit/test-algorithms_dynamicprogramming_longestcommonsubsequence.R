# Unit tests: algorithms/dynamicprogramming/longestcommonsubsequence (lcs)
#
# Author: Animesh Kumar Dubey

test_that("lcs measures the longest common subsequence", {
  expect_equal(lcs("abcde", "ace"), 3)
  expect_equal(lcs("", ""), 0)
  expect_equal(lcs("abc", "abc"), 3)
  expect_error(lcs(1, "a"), class = "tutorial_value_error")
})
