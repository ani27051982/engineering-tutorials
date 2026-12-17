# Unit tests: datastructures/heap (BinaryHeap, MinHeap, MaxHeap)
# PriorityQueue has its own file: test-datastructures_heap_priorityqueue.R
#
# Author: Animesh Kumar Dubey

test_that("a min-heap pops values in ascending order", {
  h <- MinHeap$new()
  expect_true(h$is_empty())
  for (x in c(5, 3, 8, 1, 9, 1)) h$push(x)
  expect_equal(h$size(), 6)
  expect_equal(h$peek(), 1)
  expect_equal(unlist(h$drain()), c(1, 1, 3, 5, 8, 9))
  expect_true(h$is_empty())
  expect_equal(h$drain(), list())
})

test_that("a max-heap pops values in descending order", {
  h <- MaxHeap$new()
  for (x in c(5, -3, 8, 0)) h$push(x)
  expect_equal(h$peek(), 8)
  expect_equal(h$pop(), 8)
  expect_equal(unlist(h$drain()), c(5, 0, -3))
})

test_that("pop and peek on an empty heap signal tutorial_empty_error", {
  for (h in list(MinHeap$new(), MaxHeap$new())) {
    expect_error(h$pop(), class = "tutorial_empty_error")
    expect_error(h$peek(), class = "tutorial_empty_error")
  }
})

test_that("heapify replaces the contents and builds a valid heap", {
  h <- MinHeap$new()
  h$push(100)
  h$heapify(c(9, 4, 7, 1, 8, 2))
  expect_equal(h$size(), 6)
  expect_equal(unlist(h$drain()), c(1, 2, 4, 7, 8, 9))
  h$heapify(list())                     # an empty list empties the heap
  expect_true(h$is_empty())
  h$push(3)                             # still usable afterwards
  expect_equal(h$pop(), 3)
  m <- MaxHeap$new()
  m$heapify(list(3L, 1L, 2L))           # a JSON-style list works too
  expect_equal(m$pop(), 3)
})

test_that("non-numbers are rejected without changing the heap", {
  h <- MinHeap$new()
  h$push(2)
  expect_error(h$push("a"), class = "tutorial_value_error")
  expect_error(h$push(NA), class = "tutorial_value_error")
  expect_error(h$push(c(1, 2)), class = "tutorial_value_error")
  expect_error(h$heapify(c(1, NA)), class = "tutorial_value_error")
  expect_equal(h$size(), 1)
  expect_equal(h$peek(), 2)
})

test_that("drain agrees with sort() on seeded random input", {
  set.seed(11)
  for (trial in 1:20) {
    xs <- sample(-50:50, sample(0:60, 1), replace = TRUE)
    h <- MinHeap$new()
    for (x in xs) h$push(x)
    expect_equal(as.numeric(unlist(h$drain())), as.numeric(sort(xs)))
    m <- MaxHeap$new()
    m$heapify(xs)
    expect_equal(as.numeric(unlist(m$drain())), as.numeric(sort(xs, decreasing = TRUE)))
  }
})

test_that("BinaryHeap works with any ordering function", {
  h <- BinaryHeap$new(function(a, b) nchar(a) < nchar(b))
  for (w in c("ccc", "a", "dddd", "bb")) h$push(w)
  expect_equal(unlist(h$drain()), c("a", "bb", "ccc", "dddd"))
  expect_error(BinaryHeap$new("not a function"), class = "tutorial_value_error")
})
