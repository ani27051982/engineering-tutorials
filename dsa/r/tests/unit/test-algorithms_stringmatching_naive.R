# Unit tests: algorithms/stringmatching/naive (naive_search)
#
# Author: Animesh Kumar Dubey

test_that("naive_search finds every occurrence, overlapping included", {
  expect_identical(naive_search("aaaaa", "aa"), c(0, 1, 2, 3))
  expect_identical(naive_search("abracadabra", "abra"), c(0, 7))
  expect_identical(naive_search("banana", "a"), c(1, 3, 5))
})

test_that("naive_search checks the last alignment", {
  expect_identical(naive_search("same", "same"), 0)
  expect_identical(naive_search("xab", "ab"), 1)
})

test_that("naive_search returns numeric(0) when nothing can match", {
  expect_identical(naive_search("hello", "xyz"), numeric(0))
  expect_identical(naive_search("ab", "abc"), numeric(0))
  expect_identical(naive_search("", "a"), numeric(0))
})

test_that("naive_search is case-sensitive and rejects an empty pattern", {
  expect_identical(naive_search("Aa aA", "a"), c(1, 3))
  expect_error(naive_search("abc", ""), class = "tutorial_value_error")
  expect_error(naive_search(1, "a"), class = "tutorial_value_error")
})
