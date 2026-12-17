# Unit tests: datastructures/queue (Queue, circular buffer)
#
# Author: Animesh Kumar Dubey

test_that("a new queue is empty", {
  q <- Queue$new()
  expect_true(q$is_empty())
  expect_equal(q$size(), 0)
})

test_that("dequeue returns values in FIFO order", {
  q <- Queue$new()
  for (x in 1:3) q$enqueue(x)
  expect_equal(q$peek(), 1)
  expect_equal(c(q$dequeue(), q$dequeue(), q$dequeue()), 1:3)
  expect_true(q$is_empty())
})

test_that("dequeue and peek on an empty queue signal tutorial_empty_error", {
  q <- Queue$new()
  expect_error(q$dequeue(), class = "tutorial_empty_error")
  expect_error(q$peek(), class = "tutorial_empty_error")
})

test_that("the buffer wraps around without growing", {
  q <- Queue$new()  # capacity 4
  for (round in 1:10) {
    q$enqueue(round)
    q$enqueue(round + 100)
    expect_equal(q$dequeue(), round)
    expect_equal(q$dequeue(), round + 100)
  }
  expect_true(q$is_empty())
})

test_that("growing a wrapped buffer keeps FIFO order", {
  q <- Queue$new()
  for (x in 1:3) q$enqueue(x)
  q$dequeue(); q$dequeue()          # head is now in the middle of the buffer
  for (x in 4:9) q$enqueue(x)       # wraps, then grows
  expect_equal(unlist(q$to_list()), 3:9)
  expect_equal(q$size(), 7)
})

test_that("an invalid initial capacity is rejected", {
  expect_error(Queue$new(0), class = "tutorial_value_error")
})
