# Regression: named bugs in the deque (contract section 3).
#
# Author: Animesh Kumar Dubey

test_that("deque_push_front_wraps_below_zero", {
  # Bug: a truncating % gives head = -1 when pushing at the front of slot 0.
  # R's %% is floored, so (0 - 1) %% 4 is 3.
  d <- Deque$new()
  d$push_front(1)
  d$push_front(2)
  expect_equal(unlist(d$to_list()), c(2, 1))
  expect_equal(d$get(0), 2)
  expect_equal(d$peek_back(), 1)
})

test_that("deque_grow_while_wrapped_keeps_order", {
  # Bug: growing by copying the raw buffer keeps a wrapped front segment at
  # the end of the new buffer.
  d <- Deque$new()
  d$push_front(3); d$push_front(2); d$push_back(4); d$push_front(1)  # full, head in the middle
  d$push_back(5)                                                     # grow
  expect_equal(unlist(d$to_list()), 1:5)
  expect_equal(d$pop_front(), 1)
  expect_equal(d$pop_back(), 5)
})

test_that("deque_pop_back_index_uses_head_plus_size_minus_one", {
  # Bug: pop_back reads slot (head + size) instead of (head + size - 1).
  d <- Deque$new()
  d$push_back(1); d$push_back(2); d$pop_front(); d$push_back(3)
  expect_equal(d$pop_back(), 3)
  expect_equal(d$pop_back(), 2)
  expect_true(d$is_empty())
})
