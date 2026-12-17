# Unit tests: datastructures/heap (PriorityQueue: min-priority, FIFO among equals)
#
# Author: Animesh Kumar Dubey

test_that("entries come out by ascending priority", {
  pq <- PriorityQueue$new()
  expect_true(pq$is_empty())
  pq$push(3, "c"); pq$push(1, "a"); pq$push(2, "b")
  expect_equal(pq$size(), 3)
  expect_equal(pq$peek(), list(1, "a"))
  expect_equal(pq$pop(), list(1, "a"))
  expect_equal(pq$drain(), list(list(2, "b"), list(3, "c")))
  expect_true(pq$is_empty())
})

test_that("equal priorities come out in insertion order", {
  pq <- PriorityQueue$new()
  pq$push(5, "first"); pq$push(1, "x"); pq$push(5, "second"); pq$push(5, "third")
  expect_equal(pq$pop(), list(1, "x"))
  expect_equal(vapply(pq$drain(), `[[`, "", 2), c("first", "second", "third"))
})

test_that("the sequence counter is never reset", {
  pq <- PriorityQueue$new()
  pq$push(1, "a")
  pq$pop()
  pq$push(1, "b"); pq$push(1, "c")       # pushed after the pop, still FIFO
  expect_equal(pq$pop(), list(1, "b"))
})

test_that("pop and peek on an empty queue signal tutorial_empty_error", {
  pq <- PriorityQueue$new()
  expect_error(pq$pop(), class = "tutorial_empty_error")
  expect_error(pq$peek(), class = "tutorial_empty_error")
  expect_equal(pq$drain(), list())
})

test_that("priorities must be single numbers; negative ones are fine", {
  pq <- PriorityQueue$new()
  expect_error(pq$push("high", "x"), class = "tutorial_value_error")
  expect_error(pq$push(NA, "x"), class = "tutorial_value_error")
  pq$push(-2, "neg"); pq$push(0, "zero")
  expect_equal(pq$pop(), list(-2, "neg"))
})

test_that("a stable sort by priority matches order() on seeded random input", {
  set.seed(5)
  priorities <- sample(1:5, 200, replace = TRUE)
  pq <- PriorityQueue$new()
  for (k in seq_along(priorities)) pq$push(priorities[k], k)
  popped <- vapply(pq$drain(), function(e) e[[2]], numeric(1))
  expect_equal(popped, as.numeric(order(priorities, seq_along(priorities))))
})
