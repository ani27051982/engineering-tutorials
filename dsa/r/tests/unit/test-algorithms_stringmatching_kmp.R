# Unit tests: algorithms/stringmatching/kmp (prefix_function, kmp_search)
#
# Author: Animesh Kumar Dubey

test_that("prefix_function gives the longest proper border lengths", {
  expect_identical(prefix_function(""), numeric(0))
  expect_identical(prefix_function("a"), 0)
  expect_identical(prefix_function("aaaa"), c(0, 1, 2, 3))
  expect_identical(prefix_function("ababaca"), c(0, 0, 1, 2, 3, 0, 1))
  expect_identical(prefix_function("aabaaab"), c(0, 1, 0, 1, 2, 2, 3))
})

test_that("kmp_search finds overlapping and self-overlapping matches", {
  expect_identical(kmp_search("aaaaa", "aa"), c(0, 1, 2, 3))
  expect_identical(kmp_search("aabaabaaab", "aabaa"), c(0, 3))
  expect_identical(kmp_search("ABABDABACDABABCABAB", "ABABCABAB"), 10)
})

test_that("kmp_search handles no match, long patterns and an empty text", {
  expect_identical(kmp_search("hello", "xyz"), numeric(0))
  expect_identical(kmp_search("ab", "abc"), numeric(0))
  expect_identical(kmp_search("", "a"), numeric(0))
})

test_that("kmp rejects an empty pattern and non-strings", {
  expect_error(kmp_search("abc", ""), class = "tutorial_value_error")
  expect_error(prefix_function(NA_character_), class = "tutorial_value_error")
})
