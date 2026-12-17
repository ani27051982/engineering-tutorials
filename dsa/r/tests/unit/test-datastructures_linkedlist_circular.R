# Unit tests: datastructures/linkedlist (CircularLinkedList)
#
# Author: Animesh Kumar Dubey

test_that("a new ring is empty", {
  ring <- CircularLinkedList$new()
  expect_equal(ring$size(), 0)
  expect_equal(ring$to_list(), list())
  expect_equal(ring$cycle(5), list())
  expect_equal(ring$find(1), -1)
  expect_false(ring$remove(1))
  expect_equal(ring$josephus(3), list())
  ring$rotate(4)                          # no-op on an empty ring
  expect_equal(ring$size(), 0)
})

test_that("push_front and push_back keep head and tail straight", {
  ring <- CircularLinkedList$new()
  ring$push_back(2); ring$push_front(1); ring$push_back(3)
  expect_equal(unlist(ring$to_list()), 1:3)
  expect_equal(ring$peek_front(), 1)
  expect_equal(ring$peek_back(), 3)
  expect_equal(ring$pop_front(), 1)
  expect_equal(unlist(ring$to_list()), 2:3)
})

test_that("pop and peek on an empty ring signal tutorial_empty_error", {
  ring <- CircularLinkedList$new()
  expect_error(ring$pop_front(), class = "tutorial_empty_error")
  expect_error(ring$peek_front(), class = "tutorial_empty_error")
  expect_error(ring$peek_back(), class = "tutorial_empty_error")
})

test_that("rotate moves the head forward k mod size steps", {
  ring <- CircularLinkedList$new()
  for (x in 1:5) ring$push_back(x)
  ring$rotate(2)
  expect_equal(unlist(ring$to_list()), c(3, 4, 5, 1, 2))
  ring$rotate(5)                          # a full turn changes nothing
  expect_equal(unlist(ring$to_list()), c(3, 4, 5, 1, 2))
  ring$rotate(0)
  expect_equal(ring$peek_back(), 2)
})

test_that("cycle wraps around and checks its argument", {
  ring <- CircularLinkedList$new()
  for (x in 1:3) ring$push_back(x)
  expect_equal(unlist(ring$cycle(7)), c(1, 2, 3, 1, 2, 3, 1))
  expect_equal(ring$cycle(0), list())
  expect_error(ring$cycle(-1), class = "tutorial_value_error")
  expect_error(ring$rotate(-1), class = "tutorial_value_error")
  expect_error(CircularLinkedList$new()$rotate(-2), class = "tutorial_value_error")
})

test_that("find and remove count from the head", {
  ring <- CircularLinkedList$new()
  for (x in c(5, 6, 5, 7)) ring$push_back(x)
  ring$rotate(1)                          # 6 5 7 5
  expect_equal(ring$find(5), 1)
  expect_true(ring$remove(5))
  expect_equal(unlist(ring$to_list()), c(6, 7, 5))
  expect_true(ring$remove(5))             # the tail
  expect_equal(ring$peek_back(), 7)
  ring$push_back(8)
  expect_equal(unlist(ring$to_list()), c(6, 7, 8))
  expect_false(ring$remove(5))
})

test_that("josephus eliminates every k-th value and empties the ring", {
  ring <- CircularLinkedList$new()
  for (x in 1:7) ring$push_back(x)
  expect_equal(unlist(ring$josephus(3)), c(3, 6, 2, 7, 5, 1, 4))
  expect_equal(ring$size(), 0)
  for (x in 1:4) ring$push_back(x)
  expect_equal(unlist(ring$josephus(1)), 1:4)     # k = 1: in order
  expect_error(ring$josephus(0), class = "tutorial_value_error")
  expect_error(CircularLinkedList$new()$josephus(0), class = "tutorial_value_error")
})
