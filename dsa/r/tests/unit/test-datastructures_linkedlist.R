# Unit tests: datastructures/linkedlist (LinkedList)
#
# Author: Animesh Kumar Dubey

test_that("an empty list has size 0 and fails on pop/peek", {
  lst <- LinkedList$new()
  expect_equal(lst$size(), 0)
  expect_equal(lst$to_list(), list())
  expect_error(lst$pop_front(), class = "tutorial_empty_error")
  expect_error(lst$pop_back(), class = "tutorial_empty_error")
  expect_error(lst$peek_front(), class = "tutorial_empty_error")
})

test_that("push_front and push_back build the list in order", {
  lst <- LinkedList$new()
  lst$push_back(2); lst$push_front(1); lst$push_back(3)
  expect_equal(unlist(lst$to_list()), c(1, 2, 3))
  expect_equal(lst$peek_front(), 1)
  expect_equal(lst$size(), 3)
})

test_that("pop_front and pop_back remove from the right ends", {
  lst <- LinkedList$new()
  for (x in 1:4) lst$push_back(x)
  expect_equal(lst$pop_front(), 1)
  expect_equal(lst$pop_back(), 4)
  expect_equal(unlist(lst$to_list()), c(2, 3))
})

test_that("the tail is reset after popping the last node", {
  lst <- LinkedList$new()
  lst$push_back(1)
  lst$pop_front()
  lst$push_back(2)  # would be lost if tail still pointed at the old node
  expect_equal(unlist(lst$to_list()), 2)
  lst$pop_back()
  lst$push_back(3)
  expect_equal(unlist(lst$to_list()), 3)
})

test_that("find returns the 0-based position or -1", {
  lst <- LinkedList$new()
  for (x in c(5, 7, 5)) lst$push_back(x)
  expect_equal(lst$find(5), 0)
  expect_equal(lst$find(7), 1)
  expect_equal(lst$find(42), -1)
})

test_that("remove deletes only the first occurrence", {
  lst <- LinkedList$new()
  for (x in c(5, 7, 5)) lst$push_back(x)
  expect_true(lst$remove(5))
  expect_equal(unlist(lst$to_list()), c(7, 5))
  expect_false(lst$remove(42))
})

test_that("removing the tail node moves the tail pointer", {
  lst <- LinkedList$new()
  for (x in 1:3) lst$push_back(x)
  expect_true(lst$remove(3))
  lst$push_back(4)
  expect_equal(unlist(lst$to_list()), c(1, 2, 4))
})

test_that("reverse flips the order and keeps both ends usable", {
  lst <- LinkedList$new()
  for (x in 1:4) lst$push_back(x)
  lst$reverse()
  expect_equal(unlist(lst$to_list()), 4:1)
  expect_equal(lst$peek_front(), 4)
  lst$push_back(0)
  expect_equal(lst$pop_back(), 0)
  expect_equal(lst$pop_back(), 1)
})

test_that("reverse of empty and single-element lists is a no-op", {
  lst <- LinkedList$new()
  lst$reverse()
  expect_equal(lst$size(), 0)
  lst$push_back("only")
  lst$reverse()
  expect_equal(lst$to_list(), list("only"))
})
