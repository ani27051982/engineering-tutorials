# Unit tests: algorithms/slidingwindow/minimumwindowsubstring (minimum_window_substring)
#
# Author: Animesh Kumar Dubey

test_that("minimum_window_substring finds the shortest covering window", {
  expect_identical(minimum_window_substring("ADOBECODEBANC", "ABC"), "BANC")
  expect_identical(minimum_window_substring("cabwefgewcwaefgcf", "cae"), "cwae")
  expect_identical(minimum_window_substring("bba", "ab"), "ba")
})

test_that("minimum_window_substring counts multiplicity", {
  expect_identical(minimum_window_substring("a", "aa"), "")
  expect_identical(minimum_window_substring("aa", "aa"), "aa")
})

test_that("minimum_window_substring is case-sensitive and leftmost on ties", {
  expect_identical(minimum_window_substring("aAbB", "ab"), "aAb")
  expect_identical(minimum_window_substring("abcabc", "cba"), "abc")
})

test_that("minimum_window_substring returns '' for empty input or no window", {
  expect_identical(minimum_window_substring("", "a"), "")
  expect_identical(minimum_window_substring("abc", ""), "")
  expect_identical(minimum_window_substring("abc", "d"), "")
})

test_that("minimum_window_substring rejects non-strings", {
  expect_error(minimum_window_substring(NA_character_, "a"), class = "tutorial_value_error")
  expect_error(minimum_window_substring("a", 1), class = "tutorial_value_error")
})
