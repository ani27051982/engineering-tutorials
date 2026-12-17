# Unit tests: algorithms/slidingwindow/longestsubstringwithoutrepeats (longest_substring_without_repeats)
#
# Author: Animesh Kumar Dubey

test_that("longest_substring_without_repeats finds the longest distinct window", {
  expect_identical(longest_substring_without_repeats("abcabcbb"), "abc")
  expect_identical(longest_substring_without_repeats("dvdf"), "vdf")
  expect_identical(longest_substring_without_repeats("tmmzuxt"), "mzuxt")
})

test_that("longest_substring_without_repeats never moves the start backwards", {
  expect_identical(longest_substring_without_repeats("abba"), "ab")
})

test_that("longest_substring_without_repeats keeps the leftmost window on ties", {
  expect_identical(longest_substring_without_repeats("pwwkew"), "wke")
  expect_identical(longest_substring_without_repeats("aab"), "ab")
})

test_that("longest_substring_without_repeats handles empty, spaces and case", {
  expect_identical(longest_substring_without_repeats(""), "")
  expect_identical(longest_substring_without_repeats(" "), " ")
  expect_identical(longest_substring_without_repeats("Aa"), "Aa")
  expect_identical(longest_substring_without_repeats("bbbbb"), "b")
})

test_that("longest_substring_without_repeats rejects non-strings", {
  expect_error(longest_substring_without_repeats(1), class = "tutorial_value_error")
  expect_error(longest_substring_without_repeats(c("a", "b")), class = "tutorial_value_error")
})
