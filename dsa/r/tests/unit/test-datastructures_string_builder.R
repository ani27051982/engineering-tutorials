# Unit tests: datastructures/string (StringBuilder)
#
# Author: Animesh Kumar Dubey

test_that("a new builder is empty with capacity 16", {
  sb <- StringBuilder$new()
  expect_equal(sb$length(), 0)
  expect_equal(sb$capacity(), 16)
  expect_equal(sb$to_string(), "")
})

test_that("append, insert, delete and char_at edit the text", {
  sb <- StringBuilder$new()
  sb$append("world")
  sb$insert(0, "hello ")
  sb$append("!")
  expect_equal(sb$to_string(), "hello world!")
  sb$delete(5, 11)                       # half-open [5, 11)
  expect_equal(sb$to_string(), "hello!")
  sb$insert(5, ",")
  expect_equal(sb$to_string(), "hello,!")
  expect_equal(sb$char_at(0), "h")
  expect_equal(sb$char_at(6), "!")
  sb$delete(2, 2)                        # empty range: no-op
  sb$append("")
  expect_equal(sb$length(), 7)
})

test_that("capacity doubles until the text fits, on append and on insert", {
  sb <- StringBuilder$new()
  sb$append(strrep("a", 16))
  expect_equal(sb$capacity(), 16)
  sb$insert(0, "b")                      # 17 characters
  expect_equal(sb$capacity(), 32)
  sb$append(strrep("c", 100))            # 117: 32 -> 64 -> 128
  expect_equal(sb$capacity(), 128)
  sb$clear()
  expect_equal(sb$length(), 0)
  expect_equal(sb$capacity(), 128)       # clear keeps the capacity
})

test_that("reverse works in place", {
  sb <- StringBuilder$new()
  sb$reverse()
  expect_equal(sb$to_string(), "")
  sb$append("stressed")
  sb$reverse()
  expect_equal(sb$to_string(), "desserts")
})

test_that("bad positions and arguments are rejected without changes", {
  sb <- StringBuilder$new()
  sb$append("abc")
  expect_error(sb$insert(4, "x"), class = "tutorial_index_error")
  expect_error(sb$insert(-1, "x"), class = "tutorial_index_error")
  expect_error(sb$delete(2, 1), class = "tutorial_index_error")
  expect_error(sb$delete(0, 4), class = "tutorial_index_error")
  expect_error(sb$char_at(3), class = "tutorial_index_error")
  expect_error(sb$append(42), class = "tutorial_value_error")
  expect_error(sb$append(c("a", "b")), class = "tutorial_value_error")
  expect_equal(sb$to_string(), "abc")
})
