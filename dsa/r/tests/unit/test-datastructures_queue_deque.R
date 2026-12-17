# Unit tests: datastructures/queue (Deque, circular buffer)
#
# Author: Animesh Kumar Dubey

test_that("a new deque is empty with capacity 4", {
  d <- Deque$new()
  expect_true(d$is_empty())
  expect_equal(d$size(), 0)
  expect_equal(d$capacity(), 4)
  expect_equal(d$to_list(), list())
})

test_that("it works as a queue and as a stack from either end", {
  d <- Deque$new()
  for (x in 1:3) d$push_back(x)
  expect_equal(c(d$pop_front(), d$pop_front(), d$pop_front()), 1:3)   # FIFO
  for (x in 1:3) d$push_front(x)
  expect_equal(c(d$pop_front(), d$pop_front(), d$pop_front()), 3:1)   # LIFO at the front
  for (x in 1:3) d$push_back(x)
  expect_equal(c(d$pop_back(), d$pop_back(), d$pop_back()), 3:1)      # LIFO at the back
  expect_true(d$is_empty())
})

test_that("pop and peek on an empty deque signal tutorial_empty_error", {
  d <- Deque$new()
  for (op in c("pop_front", "pop_back", "peek_front", "peek_back")) {
    expect_error(d[[op]](), class = "tutorial_empty_error")
  }
})

test_that("get indexes from the front and checks its range", {
  d <- Deque$new()
  d$push_back(2); d$push_front(1); d$push_back(3)
  expect_equal(c(d$get(0), d$get(1), d$get(2)), 1:3)
  expect_error(d$get(3), class = "tutorial_index_error")
  expect_error(d$get(-1), class = "tutorial_index_error")
  expect_equal(d$peek_front(), 1)
  expect_equal(d$peek_back(), 3)
})

test_that("pushing at the front from slot 0 wraps to the last slot", {
  d <- Deque$new()
  d$push_front(1)                         # head goes from 0 to 3, not -1
  d$push_front(0)
  d$push_back(2)
  expect_equal(unlist(d$to_list()), 0:2)
  expect_equal(d$capacity(), 4)
})

test_that("growing doubles the capacity and keeps order even when wrapped", {
  d <- Deque$new()
  d$push_back(3); d$push_front(2); d$push_front(1); d$push_back(4)   # full and wrapped
  expect_equal(d$capacity(), 4)
  d$push_front(0)                                                     # grows
  expect_equal(d$capacity(), 8)
  expect_equal(unlist(d$to_list()), 0:4)
  for (x in 5:8) d$push_back(x)
  expect_equal(d$capacity(), 16)
  expect_equal(unlist(d$to_list()), 0:8)
  while (!d$is_empty()) d$pop_back()
  expect_equal(d$capacity(), 16)          # never shrinks
})

test_that("a long mixed sequence matches a plain R vector model", {
  set.seed(7)
  d <- Deque$new()
  model <- numeric(0)
  for (step in 1:500) {
    op <- sample(4, 1)
    if (op == 1) { d$push_front(step); model <- c(step, model) }
    if (op == 2) { d$push_back(step); model <- c(model, step) }
    if (op == 3 && length(model) > 0) { expect_equal(d$pop_front(), model[1]); model <- model[-1] }
    if (op == 4 && length(model) > 0) { expect_equal(d$pop_back(), model[length(model)]); model <- model[-length(model)] }
  }
  expect_equal(as.numeric(unlist(d$to_list())), model)
})
