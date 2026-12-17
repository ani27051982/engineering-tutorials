# Regression: named bugs in the heaps (contract section 5).
#
# Author: Animesh Kumar Dubey

test_that("heap_pop_last_element", {
  # Bug: popping the only element moves the "last leaf" to the root and
  # sifts it, so the popped value reappears.
  for (h in list(MinHeap$new(), MaxHeap$new())) {
    h$push(42)
    expect_equal(h$pop(), 42)
    expect_true(h$is_empty())
    expect_error(h$peek(), class = "tutorial_empty_error")
    h$push(1)
    expect_equal(h$size(), 1)
  }
})

test_that("heap_sift_down_picks_smaller_child", {
  # Bug: sift-down swaps with the LEFT child (or the first smaller child)
  # instead of the smallest one, leaving 3 above 2.
  h <- MinHeap$new()
  h$heapify(c(1, 3, 2))
  expect_equal(h$pop(), 1)
  expect_equal(h$pop(), 2)
  m <- MaxHeap$new()
  m$heapify(c(9, 5, 7))
  expect_equal(m$pop(), 9)
  expect_equal(m$pop(), 7)                 # larger child for the max-heap
})

test_that("priority_queue_equal_priorities_are_fifo", {
  pq <- PriorityQueue$new()
  for (k in 1:10) pq$push(1, paste0("job", k))
  expect_equal(vapply(pq$drain(), `[[`, "", 2), paste0("job", 1:10))
})
