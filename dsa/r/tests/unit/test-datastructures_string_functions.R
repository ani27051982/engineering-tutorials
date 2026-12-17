# Unit tests: datastructures/string (reverse_words, is_anagram, rle_encode,
# rle_decode, longest_common_prefix)
#
# Author: Animesh Kumar Dubey

test_that("reverse_words collapses spaces and keeps other whitespace in words", {
  expect_equal(reverse_words("the sky is blue"), "blue is sky the")
  expect_equal(reverse_words("  hello   world  "), "world hello")
  expect_equal(reverse_words(""), "")
  expect_equal(reverse_words("   "), "")
  expect_equal(reverse_words("a\tb c"), "c a\tb")
  expect_error(reverse_words(NA_character_), class = "tutorial_value_error")
})

test_that("is_anagram is case-sensitive and counts every character", {
  expect_true(is_anagram("listen", "silent"))
  expect_false(is_anagram("Listen", "silent"))
  expect_false(is_anagram("rat", "car"))
  expect_false(is_anagram("a b", "ab"))
  expect_true(is_anagram("", ""))
  expect_false(is_anagram("aab", "abb"))   # same letters, different counts
  expect_error(is_anagram("a", 1), class = "tutorial_value_error")
})

test_that("rle_encode writes every count, including 1 and multi-digit ones", {
  expect_equal(rle_encode("aaabcc"), "3a1b2c")
  expect_equal(rle_encode(strrep("a", 12)), "12a")
  expect_equal(rle_encode(""), "")
  expect_equal(rle_encode("  !"), "2 1!")
  expect_error(rle_encode("a1"), class = "tutorial_value_error")
})

test_that("rle_decode follows the grammar ([1-9][0-9]* non-digit)*", {
  expect_equal(rle_decode("3a1b2c"), "aaabcc")
  expect_equal(rle_decode("12x"), strrep("x", 12))
  expect_equal(rle_decode("2a1a"), "aaa")
  expect_equal(rle_decode(""), "")
  expect_error(rle_decode("a"), class = "tutorial_value_error")       # missing count
  expect_error(rle_decode("0a"), class = "tutorial_value_error")      # zero count
  expect_error(rle_decode("02a"), class = "tutorial_value_error")     # leading zero
  expect_error(rle_decode("3a2"), class = "tutorial_value_error")     # trailing digits
})

test_that("encode and decode are inverse on seeded random strings", {
  set.seed(13)
  for (trial in 1:30) {
    s <- paste0(sample(c("a", "b", " ", "Z"), sample(0:40, 1), replace = TRUE), collapse = "")
    expect_equal(rle_decode(rle_encode(s)), s)
  }
})

test_that("longest_common_prefix scans column by column", {
  expect_equal(longest_common_prefix(c("flower", "flow", "flight")), "fl")
  expect_equal(longest_common_prefix(list("dog", "racecar")), "")
  expect_equal(longest_common_prefix(c("same", "same")), "same")
  expect_equal(longest_common_prefix(c("abc", "ab")), "ab")
  expect_equal(longest_common_prefix("alone"), "alone")
  expect_equal(longest_common_prefix(character(0)), "")
  expect_equal(longest_common_prefix(list()), "")
  expect_equal(longest_common_prefix(c("Abc", "abc")), "")
  expect_error(longest_common_prefix(list("a", 1)), class = "tutorial_value_error")
  expect_error(longest_common_prefix(c("a", NA)), class = "tutorial_value_error")
})
