# Unit tests: datastructures/array (DynamicArray)
#
# Author: Animesh Kumar Dubey

test_that("a new array is empty with capacity 4", {
  arr <- DynamicArray$new()
  expect_equal(arr$size(), 0)
  expect_equal(arr$capacity(), 4)
  expect_equal(arr$to_list(), list())
})

test_that("push appends and capacity doubles only when full", {
  arr <- DynamicArray$new()
  for (x in 1:4) arr$push(x)
  expect_equal(arr$capacity(), 4)   # exactly full, no growth yet
  arr$push(5)
  expect_equal(arr$capacity(), 8)
  expect_equal(arr$size(), 5)
  expect_equal(unlist(arr$to_list()), 1:5)
})

test_that("get and set use 0-based positions", {
  arr <- DynamicArray$new()
  arr$push("a"); arr$push("b")
  expect_equal(arr$get(0), "a")
  arr$set(1, "B")
  expect_equal(arr$get(1), "B")
})

test_that("insert at front, middle and end shifts elements", {
  arr <- DynamicArray$new()
  arr$push(2); arr$push(4)
  arr$insert(0, 1); arr$insert(2, 3); arr$insert(4, 5)
  expect_equal(unlist(arr$to_list()), 1:5)
})

test_that("remove returns the element and closes the gap", {
  arr <- DynamicArray$new()
  for (x in c(10, 20, 30)) arr$push(x)
  expect_equal(arr$remove(1), 20)
  expect_equal(unlist(arr$to_list()), c(10, 30))
  expect_equal(arr$size(), 2)
})

test_that("capacity never shrinks after removals", {
  arr <- DynamicArray$new()
  for (x in 1:9) arr$push(x)
  for (k in 1:9) arr$remove(0)
  expect_equal(arr$size(), 0)
  expect_equal(arr$capacity(), 16)
})

test_that("index_of finds the first match or returns -1", {
  arr <- DynamicArray$new()
  for (x in c(7, 8, 7)) arr$push(x)
  expect_equal(arr$index_of(7), 0)
  expect_equal(arr$index_of(8L), 1)  # integer and double compare by value
  expect_equal(arr$index_of(99), -1)
})

test_that("out-of-range positions signal tutorial_index_error", {
  arr <- DynamicArray$new()
  arr$push(1)
  expect_error(arr$get(1), class = "tutorial_index_error")
  expect_error(arr$get(-1), class = "tutorial_index_error")
  expect_error(arr$set(3, 0), class = "tutorial_index_error")
  expect_error(arr$remove(1), class = "tutorial_index_error")
  expect_error(arr$insert(2, 0), class = "tutorial_index_error")
  expect_error(arr$get(0.5), class = "tutorial_value_error")
})

test_that("a failed insert does not grow the array", {
  arr <- DynamicArray$new()
  for (x in 1:4) arr$push(x)
  expect_error(arr$insert(9, 0), class = "tutorial_index_error")
  expect_equal(arr$capacity(), 4)
})

test_that("NULL can be stored without deleting a slot", {
  arr <- DynamicArray$new()
  arr$push(1); arr$push(NULL); arr$push(3)
  expect_equal(arr$size(), 3)
  expect_null(arr$get(1))
  expect_equal(arr$get(2), 3)
})

test_that("to_list returns a copy", {
  arr <- DynamicArray$new()
  arr$push(1)
  snapshot <- arr$to_list()
  arr$set(0, 2)
  expect_equal(snapshot[[1]], 1)
})
