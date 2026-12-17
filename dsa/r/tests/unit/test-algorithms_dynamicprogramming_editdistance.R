# Unit tests: algorithms/dynamicprogramming/editdistance (edit_distance)
#
# Author: Animesh Kumar Dubey

test_that("edit_distance of empty strings is the other string's length", {
  expect_identical(edit_distance("", ""), 0)
  expect_identical(edit_distance("", "abc"), 3)
  expect_identical(edit_distance("abcd", ""), 4)
})

test_that("edit_distance counts insertions, deletions and substitutions once each", {
  expect_identical(edit_distance("kitten", "sitting"), 3)
  expect_identical(edit_distance("a", "b"), 1)          # one substitution, not delete + insert
  expect_identical(edit_distance("abc", "abxc"), 1)
  expect_identical(edit_distance("same", "same"), 0)
})

test_that("edit_distance is case-sensitive and symmetric", {
  expect_identical(edit_distance("A", "a"), 1)
  expect_identical(edit_distance("horse", "ros"), edit_distance("ros", "horse"))
})

test_that("edit_distance rejects anything but two single strings", {
  expect_error(edit_distance(1, "a"), class = "tutorial_value_error")
  expect_error(edit_distance(c("a", "b"), "a"), class = "tutorial_value_error")
  expect_error(edit_distance("a", NA_character_), class = "tutorial_value_error")
})
