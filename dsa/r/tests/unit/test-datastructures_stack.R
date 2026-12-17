# Unit tests: datastructures/stack (Stack)
#
# Author: Animesh Kumar Dubey

test_that("a new stack is empty", {
  s <- Stack$new()
  expect_true(s$is_empty())
  expect_equal(s$size(), 0)
})

test_that("pop returns values in LIFO order", {
  s <- Stack$new()
  for (x in 1:3) s$push(x)
  expect_equal(s$peek(), 3)
  expect_equal(c(s$pop(), s$pop(), s$pop()), c(3, 2, 1))
  expect_true(s$is_empty())
})

test_that("pop and peek on an empty stack signal tutorial_empty_error", {
  s <- Stack$new()
  expect_error(s$pop(), class = "tutorial_empty_error")
  expect_error(s$peek(), class = "tutorial_empty_error")
})

test_that("the stack grows past its initial capacity", {
  s <- Stack$new()
  for (x in 1:100) s$push(x)
  expect_equal(s$size(), 100)
  expect_equal(s$pop(), 100)
  expect_equal(s$peek(), 99)
})

test_that("any R value can be pushed, including lists", {
  s <- Stack$new()
  s$push(list(a = 1))
  s$push("text")
  expect_equal(s$pop(), "text")
  expect_equal(s$pop(), list(a = 1))
})
