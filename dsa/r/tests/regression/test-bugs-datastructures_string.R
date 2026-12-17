# Regression: named bugs in the string lessons (contract section 12).
#
# Author: Animesh Kumar Dubey

test_that("string_builder_insert_triggers_growth", {
  # Bug: only append() checks the capacity, so a long insert overruns the buffer.
  sb <- StringBuilder$new()
  sb$append("ab")
  sb$insert(1, strrep("x", 20))
  expect_equal(sb$capacity(), 32)
  expect_equal(sb$to_string(), paste0("a", strrep("x", 20), "b"))
})

test_that("rle_encode_writes_count_one", {
  expect_equal(rle_encode("abc"), "1a1b1c")
})

test_that("rle_decode_multi_digit_counts", {
  expect_equal(rle_decode("10a2b"), paste0(strrep("a", 10), "bb"))
  expect_equal(nchar(rle_decode("120z")), 120)
})

test_that("reverse_words_collapses_multiple_spaces", {
  expect_equal(reverse_words("a  good   example"), "example good a")
})
